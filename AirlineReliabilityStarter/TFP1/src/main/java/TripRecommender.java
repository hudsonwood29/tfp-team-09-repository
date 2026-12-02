import com.google.ortools.Loader;
import com.google.ortools.linearsolver.MPConstraint;
import com.google.ortools.linearsolver.MPObjective;
import com.google.ortools.linearsolver.MPSolver;
import com.google.ortools.linearsolver.MPVariable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class TripRecommender {

    // How many trips the solver ranks one at a time.
    // Any trips after these are added in score order.
    static int SOLVER_RANKED = 10;

    // Ranks the trips with an OR-Tools integer program (same setup as the
    // CD06 KPSolver demo).
    //
    // Decision variables: x[i] = 1 if trip i is recommended, 0 if not
    // Constraints:        pick exactly one trip
    //                     price of the pick <= max price (if the user set one)
    //                     stops of the pick <= max stops
    // Objective:          minimize the weighted score of price, travel time
    //                     and delay risk (each scaled 0 = best to 1 = worst)
    //
    // To get a ranked list, we solve, save the pick, block it (x = 0), and
    // solve again. An empty list means no trip fits the limits.
    public static List<Itinerary> rank(List<Itinerary> trips,
                                       Map<Itinerary, Double> risks,
                                       Integer maxPrice,
                                       int maxStops,
                                       double priceWeight,
                                       double timeWeight,
                                       double riskWeight) {

        List<Itinerary> ranked = new ArrayList<>();

        if (trips.isEmpty()) {
            return ranked;
        }

        double[] scores = weightedScores(trips, risks, priceWeight, timeWeight, riskWeight);

        //Load native libraries for Google OR Tools
        Loader.loadNativeLibraries();

        //create solver for integer program
        //SCIP is used for IP
        MPSolver solver = MPSolver.createSolver("SCIP");

        List<MPVariable> x = new ArrayList<>();

        //add one 0/1 variable for each trip
        for (int i = 0; i < trips.size(); i++) {
            x.add(solver.makeIntVar(0, 1, "Trip " + i));
        }

        //create variable for negative infinity
        double negInfinity = Double.NEGATIVE_INFINITY;

        //Pick exactly one trip
        MPConstraint pickOne = solver.makeConstraint(1, 1, "Pick One Trip");
        for (int i = 0; i < x.size(); i++) {
            pickOne.setCoefficient(x.get(i), 1);
        }

        //Budget constraint (only when the user entered a max price)
        if (maxPrice != null) {
            MPConstraint budget = solver.makeConstraint(negInfinity, maxPrice, "Budget");
            for (int i = 0; i < x.size(); i++) {
                budget.setCoefficient(x.get(i), trips.get(i).getPrice().doubleValue());
            }
        }

        //Connections constraint
        MPConstraint stops = solver.makeConstraint(negInfinity, maxStops, "Max Stops");
        for (int i = 0; i < x.size(); i++) {
            stops.setCoefficient(x.get(i), trips.get(i).getConnectionCount());
        }

        //Create objective function
        MPObjective obj = solver.objective();
        for (int i = 0; i < x.size(); i++) {
            obj.setCoefficient(x.get(i), scores[i]);
        }

        //Set objective to min (lower score is better)
        obj.setMinimization();

        boolean[] picked = new boolean[trips.size()];

        // AI helped me rank the trips by solving several times: after each
        // solve, the chosen trip is blocked so the next solve finds the
        // next-best trip that still fits every constraint.
        for (int round = 0; round < SOLVER_RANKED && round < trips.size(); round++) {

            //Call solver
            final MPSolver.ResultStatus resultStatus = solver.solve();

            // No trip left that fits the budget and stops limits.
            if (resultStatus != MPSolver.ResultStatus.OPTIMAL) {
                break;
            }

            for (int i = 0; i < x.size(); i++) {
                if (x.get(i).solutionValue() > 0.5) {
                    ranked.add(trips.get(i));
                    picked[i] = true;

                    //block this trip for the next solve
                    x.get(i).setBounds(0, 0);
                    break;
                }
            }
        }

        // Add the rest of the trips that fit the limits, best score first.
        // (Only happens when there are more than SOLVER_RANKED trips.)
        if (ranked.size() == SOLVER_RANKED) {
            List<Integer> rest = new ArrayList<>();

            for (int i = 0; i < trips.size(); i++) {
                if (!picked[i] && fitsLimits(trips.get(i), maxPrice, maxStops)) {
                    rest.add(i);
                }
            }

            rest.sort((a, b) -> Double.compare(scores[a], scores[b]));

            for (int i : rest) {
                ranked.add(trips.get(i));
            }
        }

        return ranked;
    }

    // Gives each trip a score from 0 (best) to 1 (worst).
    // Price, time and risk are each scaled from the cheapest/fastest/safest
    // trip (0) to the most expensive/slowest/riskiest trip (1), then the
    // weights decide how much each one counts. Unknown risk counts as 0.5.
    public static double[] weightedScores(List<Itinerary> trips,
                                          Map<Itinerary, Double> risks,
                                          double priceWeight,
                                          double timeWeight,
                                          double riskWeight) {

        double minPrice = Double.MAX_VALUE;
        double maxPrice = 0;
        double minTime = Double.MAX_VALUE;
        double maxTime = 0;
        double minRisk = Double.MAX_VALUE;
        double maxRisk = 0;

        for (Itinerary trip : trips) {
            double price = trip.getPrice().doubleValue();
            double time = trip.getTotalDurationMinutes();
            Double risk = risks.get(trip);

            minPrice = Math.min(minPrice, price);
            maxPrice = Math.max(maxPrice, price);
            minTime = Math.min(minTime, time);
            maxTime = Math.max(maxTime, time);

            if (risk != null) {
                minRisk = Math.min(minRisk, risk);
                maxRisk = Math.max(maxRisk, risk);
            }
        }

        double totalWeight = priceWeight + timeWeight + riskWeight;
        double[] scores = new double[trips.size()];

        for (int i = 0; i < trips.size(); i++) {
            Itinerary trip = trips.get(i);

            double priceScore = scale(trip.getPrice().doubleValue(), minPrice, maxPrice);
            double timeScore = scale(trip.getTotalDurationMinutes(), minTime, maxTime);

            double riskScore = 0.5;
            Double risk = risks.get(trip);
            if (risk != null) {
                riskScore = scale(risk, minRisk, maxRisk);
            }

            scores[i] = (priceWeight * priceScore
                    + timeWeight * timeScore
                    + riskWeight * riskScore) / totalWeight;
        }

        return scores;
    }

    // Turns a value into 0 (the lowest seen) through 1 (the highest seen).
    private static double scale(double value, double min, double max) {
        if (max <= min) {
            return 0;
        }
        return (value - min) / (max - min);
    }

    private static boolean fitsLimits(Itinerary trip, Integer maxPrice, int maxStops) {
        if (maxPrice != null && trip.getPrice().doubleValue() > maxPrice) {
            return false;
        }
        return trip.getConnectionCount() <= maxStops;
    }
}