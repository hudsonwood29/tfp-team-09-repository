import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class RouteDelayEvaluation {

    private static final String JANUARY = "T_ONTIME_REPORTING.csv";
    private static final String FEBRUARY = "feb.csv";
    private static final String MARCH = "march.csv";

    public static void main(String[] args) throws IOException {
        Path data = findDataFolder(args);
        System.out.println("Using data folder: " + data.toAbsolutePath());

        // Train once on January. February and March never go into training.
        RouteDelayPredictor predictor =
                RouteDelayPredictor.train(data.resolve(JANUARY));

        double baseline = predictor.trainingLateRate();
        System.out.printf("January baseline: %.2f%% late (%,d flights)%n",
                100 * baseline, predictor.trainingFlightCount());

        evaluate("February", data.resolve(FEBRUARY), predictor, baseline);
        evaluate("March", data.resolve(MARCH), predictor, baseline);

        System.out.println("\nLower Brier score is better.");
    }

    private static void evaluate(
            String month, Path csv, RouteDelayPredictor predictor, double baseline
    ) throws IOException {
        Score score = new Score();
        System.out.println("\n" + month + " (" + csv.getFileName() + ")");

        RouteDelayPredictor.readEligibleFlights(csv, flight -> {
            score.eligible++;

            // AI helped pass the BTS local hour directly instead of making
            // a fake UTC FlightSegment, which the live predictor rejected.
            RouteDelayPredictor.Result result = predictor.predictLocal(
                    flight.origin(), flight.destination(),
                    flight.hour(), flight.weekday()
            );

            if (!result.available()) {
                score.unavailable.merge(result.message(), 1L, Long::sum);
                return;
            }

            double probability = result.probability();
            if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
                throw new IllegalStateException("Invalid probability: " + probability);
            }

            int actual = flight.late(); // 1 means arrival was 15+ minutes late.
            score.scored++;
            score.lateCount += actual;

            // Compare both methods on the exact same flights.
            score.modelError += square(probability - actual);
            score.baselineError += square(baseline - actual);
        });

        System.out.printf("Eligible flights: %,d%n", score.eligible);
        System.out.printf("Flights without a prediction: %,d%n",
                score.eligible - score.scored);

        for (var entry : score.unavailable.entrySet()) {
            System.out.printf("  %,d: %s%n", entry.getValue(), entry.getKey());
        }

        System.out.printf("Flights scored by both methods: %,d%n", score.scored);

        if (score.eligible > 0) {
            System.out.printf("Prediction coverage: %.2f%%%n",
                    100.0 * score.scored / score.eligible);
        }

        if (score.scored == 0) {
            System.out.println("No predictions available to score.");
            return;
        }

        System.out.printf("Actual late-arrival rate on scored flights: %.2f%%%n",
                100.0 * score.lateCount / score.scored);
        System.out.printf("Model Brier score:    %.5f%n",
                score.modelError / score.scored);
        System.out.printf("Baseline Brier score: %.5f%n",
                score.baselineError / score.scored);
    }

    private static Path findDataFolder(String[] args) throws IOException {
        List<Path> candidates = args.length > 0
                ? List.of(Path.of(args[0]))
                : List.of(
                Path.of("Data"),
                Path.of("TFP1", "Data"),
                Path.of("AirlineReliabilityStarter", "TFP1", "Data")
        );

        for (Path folder : candidates) {
            if (Files.isRegularFile(folder.resolve(JANUARY))
                    && Files.isRegularFile(folder.resolve(FEBRUARY))
                    && Files.isRegularFile(folder.resolve(MARCH))) {
                return folder;
            }
        }

        throw new IOException("Could not find " + JANUARY + ", "
                + FEBRUARY + ", and " + MARCH + ". Checked: "
                + candidates.stream().map(Path::toAbsolutePath).toList());
    }

    private static double square(double value) {
        return value * value;
    }

    private static class Score {
        long eligible;
        long scored;
        long lateCount;
        double modelError;
        double baselineError;
        final Map<String, Long> unavailable = new TreeMap<>();
    }
}