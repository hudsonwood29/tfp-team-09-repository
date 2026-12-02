import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Trains the team's RouteDelayPredictor once, when the website starts, so
 * every search can use it without retraining. It learns from the January
 * BTS file, the same as RouteDelayEvaluation and IgnavTestDemoReese.
 */
public class DelayModel {

    private static final String JANUARY = "T_ONTIME_REPORTING.csv";

    // One copy for the whole website, loaded the first time it is needed.
    private static RouteDelayPredictor predictor;
    private static String problem;
    private static boolean loaded = false;

    // Returns the trained model, or null if it could not be trained.
    public static RouteDelayPredictor shared() {
        if (!loaded) {
            loaded = true;
            load();
        }
        return predictor;
    }

    // Explains why the model is missing, or null when it loaded fine.
    public static String problem() {
        shared();
        return problem;
    }

    private static void load() {
        // Same folders RouteDelayEvaluation checks, because IntelliJ may start
        // the program from TFP1 or from the repository folder.
        List<Path> folders = List.of(
                Path.of("Data"),
                Path.of("TFP1", "Data"),
                Path.of("AirlineReliabilityStarter", "TFP1", "Data")
        );

        for (Path folder : folders) {
            Path csv = folder.resolve(JANUARY);

            if (Files.isRegularFile(csv)) {
                try {
                    System.out.println("Training the delay model on " + csv.toAbsolutePath());
                    predictor = RouteDelayPredictor.train(csv);
                    System.out.println("Delay model ready.");
                } catch (IOException | RuntimeException e) {
                    problem = "Delay risk is off: the model could not be trained ("
                            + e.getMessage() + ").";
                }
                return;
            }
        }

        problem = "Delay risk is off: " + JANUARY + " was not found in the Data folder.";
    }
}
