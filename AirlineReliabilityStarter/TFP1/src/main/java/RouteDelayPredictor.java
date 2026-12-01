import smile.classification.LogisticRegression;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;

public class RouteDelayPredictor {

    private static final int TRAINING_LIMIT = 50_000;

    private final LogisticRegression model;
    private final Set<String> routes;
    private final int trainingFlightCount;
    private final double trainingLateRate;

    private RouteDelayPredictor(
            LogisticRegression model,
            Set<String> routes,
            int trainingFlightCount,
            double trainingLateRate
    ) {
        this.model = model;
        this.routes = Set.copyOf(routes);
        this.trainingFlightCount = trainingFlightCount;
        this.trainingLateRate = trainingLateRate;
    }

    public static RouteDelayPredictor train(Path csv) throws IOException {
        TrainingData training = new TrainingData();
        readEligibleFlights(csv, training::add);

        if (!training.labels.contains(0) || !training.labels.contains(1)) {
            throw new IOException("Training needs both late and non-late flights.");
        }

        double[][] x = training.samples.toArray(new double[0][]);
        int[] y = training.labels.stream().mapToInt(Integer::intValue).toArray();

        System.out.printf(
                "Training route/time fallback on %,d of %,d flights.%n",
                y.length, training.eligible
        );

        return new RouteDelayPredictor(
                LogisticRegression.fit(x, y),
                training.routes,
                training.eligible,
                (double) training.lateCount / training.eligible
        );
    }

    public Result predict(FlightSegment segment) {
        if (segment == null) {
            return new Result(null, "Flight segment is missing.");
        }

        String origin = segment.getDepartureAirport();
        String destination = segment.getArrivalAirport();

        if (!routes.contains(routeKey(origin, destination))) {
            return new Result(null, "Route was not present in training data.");
        }

        var departure = segment.getDepartureTime();

        // Ignav uses UTC as a fallback if the local zone is missing.
        if (departure.getZone().normalized().equals(ZoneOffset.UTC)) {
            return new Result(null, "Local departure time zone is unavailable.");
        }

        return predictLocal(
                origin, destination,
                departure.getHour(),
                departure.getDayOfWeek().getValue()
        );
    }

    // AI helped share the same prediction code between Ignav and the BTS test.
    // BTS departure times are already local, so this method needs no time zone.
    public Result predictLocal(
            String origin, String destination, int hour, int weekday
    ) {
        if (origin == null || destination == null) {
            return new Result(null, "An airport code is missing.");
        }

        if (hour < 0 || hour > 23 || weekday < 1 || weekday > 7) {
            return new Result(null, "Local departure hour or weekday is invalid.");
        }

        origin = clean(origin);
        destination = clean(destination);

        if (!routes.contains(routeKey(origin, destination))) {
            return new Result(null, "Route was not present in training data.");
        }

        double[] x = features(origin, destination, hour, weekday);
        double[] probabilities = new double[2];
        model.predict(x, probabilities);

        return new Result(
                probabilities[1],
                "Experimental route/time estimate; airline is not included."
        );
    }

    public int trainingFlightCount() {
        return trainingFlightCount;
    }

    public double trainingLateRate() {
        return trainingLateRate;
    }

    private static double[] features(
            String origin, String destination, int hour, int weekday
    ) {
        // Keep the same encoding as the original live predictor.
        return BTSMonthlyTraining.predictionFeatures(
                "ROUTE_ONLY", origin, destination, hour, weekday
        );
    }

    // Training and evaluation share the same CSV reader and eligibility rules.
    static void readEligibleFlights(Path csv, Consumer<BtsFlight> useFlight)
            throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(csv)) {
            String header = reader.readLine();

            if (header == null) {
                throw new IOException("Empty BTS file: " + csv.toAbsolutePath());
            }

            List<String> names = splitCsvLine(header.replace("\uFEFF", ""));
            Map<String, Integer> columns = new HashMap<>();

            for (int i = 0; i < names.size(); i++) {
                columns.put(clean(names.get(i)), i);
            }

            int originIndex = required(columns, "ORIGIN", csv);
            int destinationIndex = required(columns, "DEST", csv);
            int departureIndex = required(columns, "CRS_DEP_TIME", csv);
            int weekdayIndex = required(columns, "DAY_OF_WEEK", csv);
            int cancelledIndex = required(columns, "CANCELLED", csv);
            int divertedIndex = required(columns, "DIVERTED", csv);
            int lateIndex = required(columns, "ARR_DEL15", csv);

            String line;
            long lineNumber = 1;

            while ((line = reader.readLine()) != null) {
                lineNumber++;

                if (line.isBlank()) {
                    continue;
                }

                List<String> values = splitCsvLine(line);

                if (values.size() != names.size()) {
                    throw new IOException(csv.getFileName() + ", line "
                            + lineNumber + ": unexpected CSV field count.");
                }

                int cancelled = number(values.get(cancelledIndex));
                int diverted = number(values.get(divertedIndex));
                int late = number(values.get(lateIndex));
                int time = number(values.get(departureIndex));
                int weekday = number(values.get(weekdayIndex));

                String origin = clean(values.get(originIndex));
                String destination = clean(values.get(destinationIndex));

                if (cancelled != 0 || diverted != 0
                        || (late != 0 && late != 1)
                        || time < 0 || time > 2400 || time % 100 >= 60
                        || weekday < 1 || weekday > 7
                        || !airportCode(origin) || !airportCode(destination)) {
                    continue;
                }

                // Keep the original training convention: 2400 maps to hour 0.
                int hour = (time / 100) % 24;
                useFlight.accept(new BtsFlight(
                        origin, destination, hour, weekday, late
                ));
            }
        }
    }

    private static List<String> splitCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;

        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);

            if (ch == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (ch == ',' && !quoted) {
                values.add(field.toString());
                field.setLength(0);
            } else {
                field.append(ch);
            }
        }

        values.add(field.toString());
        return values;
    }

    private static int required(Map<String, Integer> columns, String name, Path csv)
            throws IOException {
        Integer index = columns.get(name);
        if (index == null) {
            throw new IOException("Missing BTS column " + name + " in " + csv);
        }
        return index;
    }

    private static boolean airportCode(String code) {
        if (code.length() != 3) {
            return false;
        }

        for (int i = 0; i < code.length(); i++) {
            char ch = code.charAt(i);
            if (ch < 'A' || ch > 'Z') {
                return false;
            }
        }

        return true;
    }

    private static String routeKey(String origin, String destination) {
        return origin + "-" + destination;
    }

    private static String clean(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static int number(String value) {
        try {
            double result = Double.parseDouble(value.trim());

            if (!Double.isFinite(result) || result != Math.rint(result)
                    || result < 0 || result > Integer.MAX_VALUE) {
                return -1;
            }

            return (int) result;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static record BtsFlight(
            String origin, String destination, int hour, int weekday, int late
    ) {}

    private static class TrainingData {
        final List<double[]> samples = new ArrayList<>();
        final List<Integer> labels = new ArrayList<>();
        final Set<String> routes = new HashSet<>();
        final Random random = new Random(42);
        int eligible;
        int lateCount;

        void add(BtsFlight flight) {
            routes.add(routeKey(flight.origin(), flight.destination()));
            eligible++;
            lateCount += flight.late();

            // AI helped keep a random sample across the whole January file.
            int index = samples.size() < TRAINING_LIMIT
                    ? samples.size()
                    : random.nextInt(eligible);

            if (index >= TRAINING_LIMIT) {
                return;
            }

            double[] x = features(
                    flight.origin(), flight.destination(),
                    flight.hour(), flight.weekday()
            );

            if (index == samples.size()) {
                samples.add(x);
                labels.add(flight.late());
            } else {
                samples.set(index, x);
                labels.set(index, flight.late());
            }
        }
    }

    public record Result(Double probability, String message) {
        public boolean available() {
            return probability != null;
        }
    }
}