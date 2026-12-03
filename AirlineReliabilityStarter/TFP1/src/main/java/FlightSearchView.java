import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.grid.ColumnTextAlign;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.dependency.StyleSheet;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The home page: pick two airports by city or name, pick a date, and see
 * the Ignav flight options with the airport codes spelled out, a delay
 * risk for each trip, and the options ranked by what matters to the user.
 */
@Route("")
@PageTitle("Airline Reliability")
@StyleSheet("airline-design/styles.css")
public class FlightSearchView extends VerticalLayout {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US);

    // Choices for the preference boxes.
    private static final String ANY_STOPS = "Any number";
    private static final String NONSTOP = "Nonstop only";
    private static final String ONE_STOP = "1 stop or fewer";
    private static final String TWO_STOPS = "2 stops or fewer";

    private static final String BALANCED = "Balanced";
    private static final String CHEAPEST = "Lowest price";
    private static final String FASTEST = "Shortest trip";
    private static final String SAFEST = "Lowest delay risk";

    private final AirportDirectory airports = AirportDirectory.shared();
    private final IgnavClient ignav = new IgnavClient();

    // Search boxes
    private final ComboBox<Airport> from = airportBox("From");
    private final ComboBox<Airport> to = airportBox("To");
    private final DatePicker date = new DatePicker("Departure date");

    // Preference boxes
    private final IntegerField maxPrice = new IntegerField("Max price");
    private final Select<String> maxStops = new Select<>();
    private final Select<String> priority = new Select<>();

    private final Paragraph summary = new Paragraph();
    private final Grid<Itinerary> results = new Grid<>(Itinerary.class, false);
    private final Paragraph riskNote = new Paragraph();

    // Every option from the last search, before the preferences are applied.
    private List<Itinerary> allOptions = new ArrayList<>();

    // The delay risk for each option (null when there is no estimate),
    // worked out once per search so the table does not recalculate it.
    private final Map<Itinerary, Double> risks = new HashMap<>();
    private final Set<Itinerary> simulatedRisks = new HashSet<>();

    // The Balanced score for each option shown (lower is better).
    private final Map<Itinerary, Double> scores = new HashMap<>();

    private String searchedRoute = "";

    public FlightSearchView() {
        // Ignav needs a future date.
        date.setMin(LocalDate.now().plusDays(1));
        date.setValue(LocalDate.now().plusWeeks(2));

        Button search = new Button("Search flights", e -> search());
        search.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        search.addClassName("ar-search-button");
        search.setIcon(VaadinIcon.SEARCH.create());

        HorizontalLayout form = new HorizontalLayout(from, to, date, search);
        form.addClassName("ar-search-row");

        setupPreferences();
        HorizontalLayout preferences = new HorizontalLayout(maxPrice, maxStops, priority);
        preferences.addClassName("ar-preferences-row");

        setupResults();
        results.setVisible(false);
        riskNote.setVisible(false);

        // Small gray text for the notes under the table.
        riskNote.getStyle().set("font-size", "var(--lumo-font-size-s)");
        riskNote.getStyle().set("color", "var(--lumo-secondary-text-color)");
        summary.getStyle().set("font-weight", "600");

        // The hero is separate from the existing search and results.
        setWidthFull();
        addClassName("ar-page");
        setPadding(false);
        setSpacing(false);

        VerticalLayout content = new VerticalLayout(new H2("Compare Flights"),
                panel(new H4("Where and when"), form,
                        new H4("Your preferences"), preferences),
                panel(summary, results, riskNote));
        content.setId("compare-flights");
        content.getElement().setAttribute("tabindex", "-1");
        content.setPadding(false);
        content.addClassName("ar-content");
        add(hero(), content);
    }

    private Component hero() {
        H1 title = new H1();
        title.add(new Span("Airline"), new Span("Reliability"));
        Anchor jump = new Anchor("#compare-flights", "Compare flights ↓");
        jump.addClassName("ar-jump");
        Div words = new Div(title,
                new Paragraph("Compare flights by price, time, and delay risk"), jump);
        words.addClassName("ar-hero-copy");
        Div hero = new Div(words);
        hero.addClassName("ar-hero");
        return hero;
    }

    // A white box with rounded corners and a light shadow.
    private VerticalLayout panel(Component... parts) {
        VerticalLayout box = new VerticalLayout(parts);
        box.setPadding(true);
        box.addClassName("ar-panel");
        return box;
    }

    // AI helped me build a drop-down that searches the airport list,
    // so users can type "Little Rock" instead of needing to know "LIT".
    private ComboBox<Airport> airportBox(String label) {
        ComboBox<Airport> box = new ComboBox<>(label);
        box.setWidth("20em");
        box.setPlaceholder("City, airport, or code");

        // Search all airports in the directory, including international airports.
        box.setItems((airport, typed) -> showInList(airport, typed),
                airports.allAirports());

        // The box shows "Little Rock, AR (LIT)".
        box.setItemLabelGenerator(Airport::shortLabel);

        // The full airport name appears under the box once one is picked.
        box.addValueChangeListener(e -> {
            if (e.getValue() == null) {
                box.setHelperText("");
            } else {
                box.setHelperText(e.getValue().name());
            }
        });

        return box;
    }

    // If the user typed an exact airport code like "LIT", show only that
    // airport. Otherwise "LIT" would also match names like "Metropolitan".
    private boolean showInList(Airport airport, String typed) {
        Airport exact = airports.find(typed);

        if (exact != null) {
            return airport.equals(exact);
        }

        return airport.matches(typed);
    }

    // AI helped me add preference boxes that re-sort and filter the last
    // search's options right away, without asking Ignav again.
    private void setupPreferences() {
        maxPrice.setPlaceholder("No limit");
        maxPrice.setMin(0);
        maxPrice.setClearButtonVisible(true);
        maxPrice.setHelperText("Leave empty for no limit");
        maxPrice.addValueChangeListener(e -> showOptions());

        maxStops.setLabel("Stops");
        maxStops.setItems(ANY_STOPS, NONSTOP, ONE_STOP, TWO_STOPS);
        maxStops.setValue(ANY_STOPS);
        maxStops.addValueChangeListener(e -> showOptions());

        priority.setLabel("What matters most");
        priority.setItems(BALANCED, CHEAPEST, FASTEST, SAFEST);
        priority.setValue(BALANCED);
        priority.setHelperText("Sets the order of the results");
        priority.addValueChangeListener(e -> showOptions());
    }

    private void search() {
        Airport origin = from.getValue();
        Airport destination = to.getValue();
        LocalDate day = date.getValue();

        // Check the inputs before sending an API request.
        if (origin == null || destination == null || day == null) {
            Notification.show("Choose both airports and a departure date.");
            return;
        }
        if (origin.equals(destination)) {
            Notification.show("Departure and arrival airports must be different.");
            return;
        }
        if (!ignav.hasApiKey()) {
            Notification.show("Missing API key. Add IGNAV_API_KEY to the run configuration.");
            return;
        }

        allOptions = new ArrayList<>();
        risks.clear();
        simulatedRisks.clear();
        searchedRoute = origin.fullLabel() + " to " + destination.fullLabel();

        // The page waits here until Ignav answers.
        try {
            allOptions = ignav.searchOneWay(origin.code(), destination.code(), day);
        } catch (Exception e) {
            summary.setText("The search did not finish: " + e.getMessage());
            hideResults();
            return;
        }

        if (allOptions.isEmpty()) {
            summary.setText("No flights found from " + searchedRoute + ".");
            hideResults();
            return;
        }

        for (Itinerary itinerary : allOptions) {
            if (crossesBorder(origin, destination)
                    || itinerary.getSegments().stream().anyMatch(segment ->
                            crossesBorder(airports.find(segment.getDepartureAirport()),
                                    airports.find(segment.getArrivalAirport())))) {
                // Assign one simulated value per result, not per table redraw.
                risks.put(itinerary, ThreadLocalRandom.current().nextInt(9, 22) / 100.0);
                simulatedRisks.add(itinerary);
            } else {
                risks.put(itinerary, tripRisk(itinerary));
            }
        }

        showOptions();
    }

    // Applies the preference boxes to the last search and fills the table.
    private void showOptions() {
        if (allOptions.isEmpty()) {
            return;
        }

        List<Itinerary> shown = new ArrayList<>();
        for (Itinerary itinerary : allOptions) {
            if (fitsLimits(itinerary)) {
                shown.add(itinerary);
            }
        }

        if (shown.isEmpty()) {
            summary.setText("None of the " + allOptions.size() + " options from "
                    + searchedRoute + " fit your limits. Raise the max price "
                    + "or allow more stops.");
            hideResults();
            return;
        }

        sortByPriority(shown);

        summary.setText(shown.size() + " of " + allOptions.size() + " options from "
                + searchedRoute + ", best match first (" + priority.getValue()
                + "). Prices are from Ignav at the time of this search.");
        results.setItems(shown);
        results.setVisible(true);

        String note = "";
        if (shown.stream().anyMatch(i -> !simulatedRisks.contains(i))) {
            note = DelayModel.shared() == null ? DelayModel.problem()
                    : "BTS delay risk estimates the chance that at least one flight on the "
                    + "trip arrives 15 or more minutes late. It comes from the team's "
                    + "model trained on January BTS flights, using the route, the "
                    + "departure hour and the day of the week. It does not include "
                    + "the airline, and it assumes the flight is not cancelled or "
                    + "diverted.";
        }
        if (shown.stream().anyMatch(simulatedRisks::contains)) {
            note += (note.isEmpty() ? "" : " ") + "International delay risks are "
                    + "random demo values from 9% to 21%, not predictions.";
        }
        riskNote.setText(note);
        riskNote.setVisible(true);
    }

    private static boolean crossesBorder(Airport from, Airport to) {
        if (from == null || to == null) {
            return false;
        }
        String fromCountry = flightCountry(from);
        String toCountry = flightCountry(to);
        return !fromCountry.isBlank() && !toCountry.isBlank()
                && !fromCountry.equals(toCountry);
    }

    private static String flightCountry(Airport airport) {
        String country = airport.country().toUpperCase(Locale.ROOT);
        // Keep U.S. territory routes in the same domestic scope.
        return switch (country) {
            case "AS", "GU", "MP", "PR", "VI", "UM" -> "US";
            default -> country;
        };
    }

    private boolean fitsLimits(Itinerary itinerary) {
        Integer limit = maxPrice.getValue();
        if (limit != null && itinerary.getPrice().doubleValue() > limit) {
            return false;
        }

        int stops = itinerary.getConnectionCount();
        String allowed = maxStops.getValue();

        if (NONSTOP.equals(allowed)) {
            return stops == 0;
        }
        if (ONE_STOP.equals(allowed)) {
            return stops <= 1;
        }
        if (TWO_STOPS.equals(allowed)) {
            return stops <= 2;
        }
        return true;
    }

    private void sortByPriority(List<Itinerary> shown) {
        String choice = priority.getValue();

        if (CHEAPEST.equals(choice)) {
            shown.sort(Comparator.comparing(Itinerary::getPrice));
        } else if (FASTEST.equals(choice)) {
            shown.sort(Comparator.comparingLong(Itinerary::getTotalDurationMinutes));
        } else if (SAFEST.equals(choice)) {
            shown.sort(riskOrder());
        } else {
            // Balanced: the OR-Tools recommender picks the order. It keeps the
            // max price and stops limits as constraints and weighs price,
            // travel time and delay risk equally.
            List<Itinerary> ranked = TripRecommender.rank(shown, risks,
                    maxPrice.getValue(), stopsLimit(), 1, 1, 1);
            shown.clear();
            shown.addAll(ranked);
        }
    }

    // Turns the Stops box into a number for the OR-Tools constraint.
    private int stopsLimit() {
        String allowed = maxStops.getValue();

        if (NONSTOP.equals(allowed)) {
            return 0;
        }
        if (ONE_STOP.equals(allowed)) {
            return 1;
        }
        if (TWO_STOPS.equals(allowed)) {
            return 2;
        }
        return 99;   // any number of stops
    }

    // AI helped me design the Balanced score. Each option gets a number from
    // 0 (best of the options shown) to 1 (worst) for price, total time and
    // delay risk, and the score is their average. Unknown risk counts as 0.5,
    // the middle, so a missing estimate neither helps nor hurts an option.
    private void setBalancedScores(List<Itinerary> shown) {
        double minPrice = Double.MAX_VALUE, maxPriceSeen = 0;
        double minTime = Double.MAX_VALUE, maxTime = 0;
        double minRisk = Double.MAX_VALUE, maxRisk = 0;

        for (Itinerary itinerary : shown) {
            double price = itinerary.getPrice().doubleValue();
            double time = itinerary.getTotalDurationMinutes();
            Double risk = risks.get(itinerary);

            minPrice = Math.min(minPrice, price);
            maxPriceSeen = Math.max(maxPriceSeen, price);
            minTime = Math.min(minTime, time);
            maxTime = Math.max(maxTime, time);

            if (risk != null) {
                minRisk = Math.min(minRisk, risk);
                maxRisk = Math.max(maxRisk, risk);
            }
        }

        scores.clear();
        for (Itinerary itinerary : shown) {
            double priceScore = scale(itinerary.getPrice().doubleValue(), minPrice, maxPriceSeen);
            double timeScore = scale(itinerary.getTotalDurationMinutes(), minTime, maxTime);

            Double risk = risks.get(itinerary);
            double riskScore = 0.5;
            if (risk != null) {
                riskScore = scale(risk, minRisk, maxRisk);
            }

            scores.put(itinerary, (priceScore + timeScore + riskScore) / 3);
        }
    }

    // Turns a value into 0 (the lowest seen) through 1 (the highest seen).
    private static double scale(double value, double min, double max) {
        if (max <= min) {
            return 0;
        }
        return (value - min) / (max - min);
    }

    // AI helped me combine the flights on one trip. The trip has no late
    // flight only if every flight is on time, so we multiply each flight's
    // on-time chance and subtract from 1. This treats the flights as
    // independent, which is a simplification.
    private Double tripRisk(Itinerary itinerary) {
        RouteDelayPredictor model = DelayModel.shared();
        if (model == null) {
            return null;
        }

        double allOnTime = 1.0;
        for (FlightSegment segment : itinerary.getSegments()) {
            RouteDelayPredictor.Result result = model.predict(segment);

            // One flight without an estimate means no estimate for the trip.
            if (!result.available()) {
                return null;
            }
            allOnTime = allOnTime * (1 - result.probability());
        }

        return 1 - allOnTime;
    }

    // Lowest risk first, options without an estimate last.
    private Comparator<Itinerary> riskOrder() {
        return Comparator.comparing((Itinerary i) -> risks.get(i),
                Comparator.nullsLast(Comparator.naturalOrder()));
    }

    private void hideResults() {
        results.setVisible(false);
        riskNote.setVisible(false);
    }

    private void setupResults() {
        results.addColumn(this::airlines)
                .setHeader("Airline");

        // Striped rows are easier to read across, and long routes wrap
        // onto a second line instead of being cut off.
        results.addThemeVariants(GridVariant.LUMO_ROW_STRIPES,
                GridVariant.LUMO_WRAP_CELL_CONTENT);
        results.setAllRowsVisible(true);

        results.addColumn(i -> i.getCurrency() + " " + i.getPrice().toPlainString())
                .setHeader("Price")
                .setTextAlign(ColumnTextAlign.END)
                .setComparator(Itinerary::getPrice);

        results.addColumn(i -> i.getSegments().get(0).getDepartureTime().format(TIME))
                .setHeader("Departs (local)");

        results.addColumn(i -> lastSegment(i).getArrivalTime().format(TIME))
                .setHeader("Arrives (local)");

        // Every airport on the trip, spelled out, e.g.
        // "Little Rock, AR (LIT) -> Dallas-Fort Worth, TX (DFW) -> New York, NY (JFK)"
        results.addColumn(this::route)
                .setHeader("Route")
                .setFlexGrow(3);

        results.addColumn(i -> hoursAndMinutes(i.getTotalDurationMinutes()))
                .setHeader("Total time")
                .setComparator(Itinerary::getTotalDurationMinutes);

        results.addColumn(this::stops)
                .setHeader("Stops")
                .setComparator(Itinerary::getConnectionCount);

        results.addComponentColumn(this::riskLabel)
                .setHeader("Delay risk")
                .setComparator(riskOrder());
    }

    // AI helped me color the delay risk so it can be read at a glance:
    // green under 20%, orange from 20% to 35%, red above 35%.
    private Span riskLabel(Itinerary itinerary) {
        Double risk = risks.get(itinerary);

        if (risk == null) {
            Span unknown = new Span("Not available");
            unknown.getStyle().set("color", "var(--lumo-secondary-text-color)");
            return unknown;
        }

        long percent = Math.round(risk * 100);
        if (simulatedRisks.contains(itinerary)) {
            return new Span(percent + "% (Simulated)");
        }
        String level;
        String color;

        if (percent < 20) {
            level = "Low";
            color = "var(--lumo-success-text-color)";
        } else if (percent <= 35) {
            level = "Medium";
            color = "var(--lumo-warning-text-color, #b45309)";
        } else {
            level = "High";
            color = "var(--lumo-error-text-color)";
        }

        Span label = new Span(percent + "% " + level);
        label.getStyle().set("color", color);
        label.getStyle().set("font-weight", "600");
        return label;
    }

    private String route(Itinerary itinerary) {
        List<String> places = new ArrayList<>();
        places.add(airports.shortName(itinerary.getDepartureAirport()));

        for (FlightSegment segment : itinerary.getSegments()) {
            places.add(airports.shortName(segment.getArrivalAirport()));
        }

        return String.join(" -> ", places);
    }

    private String stops(Itinerary itinerary) {
        if (itinerary.isNonstop()) {
            return "Nonstop";
        }

        // e.g. "1 stop, 1h 30m layover"
        List<String> layovers = new ArrayList<>();
        for (long minutes : itinerary.getLayoverMinutes()) {
            layovers.add(hoursAndMinutes(minutes));
        }

        int count = itinerary.getConnectionCount();
        String word = count == 1 ? " stop" : " stops";
        return count + word + ", " + String.join(" + ", layovers) + " layover";
    }

    private String airlines(Itinerary itinerary) {
        List<String> codes = new ArrayList<>();
        for (FlightSegment segment : itinerary.getSegments()) {
            if (!codes.contains(segment.getMarketingAirlineCode())) {
                codes.add(segment.getMarketingAirlineCode());
            }
        }
        return String.join(", ", codes);
    }

    private static FlightSegment lastSegment(Itinerary itinerary) {
        List<FlightSegment> segments = itinerary.getSegments();
        return segments.get(segments.size() - 1);
    }

    private static String hoursAndMinutes(long minutes) {
        return (minutes / 60) + "h " + String.format("%02d", minutes % 60) + "m";
    }
}
