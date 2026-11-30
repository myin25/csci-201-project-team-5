package edu.usc.team5.servlet;

import edu.usc.team5.model.Event;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.service.EventService;
import edu.usc.team5.service.EventService.InvalidEventException;
import edu.usc.team5.service.EventService.NewEvent;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The USC game calendar and the events (games) on it.
 *
 * <ul>
 *   <li>{@code GET  /api/events?month=2026-12} - every game in that month (USC time), each with
 *       how many listings are still open and the lowest current price. Without {@code month},
 *       every upcoming game.</li>
 *   <li>{@code GET  /api/events/{gameId}} - one game and its open listings, for the event page</li>
 *   <li>{@code POST /api/events} - add a game (admins only). Body:
 *       {@code {"opponent":"UCLA","gameDate":"2026-12-05T03:30:00Z","location":"LA Memorial Coliseum","description":"..."}}</li>
 * </ul>
 *
 * <p>Reading the calendar needs no login, so guests can browse. Every list response includes
 * {@code canCreate}, so the page knows whether to show the "Add game" form.
 */
@WebServlet("/api/events/*")
public class EventServlet extends BaseApiServlet {

    private final EventService events;

    public EventServlet() {
        this(new EventService());
    }

    /** For tests: pass an EventService built on a mock DatabaseManager. */
    public EventServlet(EventService events) {
        this.events = events;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        try {
            if (pathParts(req).length > 0) {
                writeEvent(req, res);
            } else {
                writeCalendar(req, res);
            }
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        if (pathParts(req).length > 0) {
            throw new ApiException(HttpServletResponse.SC_NOT_FOUND, "Not found");
        }
        requireUserId(req);
        if (!isAdmin(req)) {
            throw new ApiException(HttpServletResponse.SC_FORBIDDEN, "Only admins can add games");
        }
        NewEvent input = readJson(req, NewEvent.class);
        try {
            int gameId = events.createEvent(input);
            Event created = events.getEvent(gameId)
                .orElseThrow(() -> new ApiException(500, "Something went wrong"));
            writeJson(res, HttpServletResponse.SC_CREATED, eventBody(created, true));
        } catch (InvalidEventException e) {
            throw new ApiException(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    // ---------------------------------------------------------------- GET helpers

    /** GET /api/events or /api/events?month=YYYY-MM */
    private void writeCalendar(HttpServletRequest req, HttpServletResponse res)
            throws SQLException, IOException {
        String monthParam = req.getParameter("month");
        List<Event> found;
        Map<String, Object> body = new LinkedHashMap<>();
        if (monthParam == null || monthParam.isBlank()) {
            found = events.getUpcomingEvents();
        } else {
            YearMonth month = parseMonth(monthParam);
            found = events.getEventsInMonth(month);
            body.put("month", month.toString());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (Event event : found) {
            list.add(eventBody(event, false));
        }
        body.put("timeZone", EventService.USC_ZONE.getId());
        body.put("canCreate", isAdmin(req));
        body.put("events", list);
        writeJson(res, body);
    }

    /** GET /api/events/{gameId} */
    private void writeEvent(HttpServletRequest req, HttpServletResponse res)
            throws SQLException, IOException {
        int gameId = pathId(req, 0);
        Optional<Event> event = events.getEvent(gameId);
        if (event.isEmpty()) {
            throw new ApiException(HttpServletResponse.SC_NOT_FOUND, "That game isn't on the calendar");
        }
        Map<String, Object> body = eventBody(event.get(), true);
        body.put("canCreate", isAdmin(req));
        writeJson(res, body);
    }

    private static YearMonth parseMonth(String value) {
        try {
            return YearMonth.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new ApiException(HttpServletResponse.SC_BAD_REQUEST, "month must look like 2026-12");
        }
    }

    private boolean isAdmin(HttpServletRequest req) {
        return "ADMIN".equals(currentRole(req));
    }

    // ---------------------------------------------------------------- JSON shapes

    /**
     * One event as JSON. Money goes out as strings (see README: a JSON number loses cents).
     * The listing details are only included when {@code withListings} is true, so the month
     * view stays small.
     */
    static Map<String, Object> eventBody(Event event, boolean withListings) {
        Game game = event.getGame();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("gameId", game.gameId());
        body.put("opponent", game.opponent());
        body.put("gameDate", game.gameDate().toString());
        body.put("location", game.location());
        body.put("description", game.description());
        body.put("activeListingCount", event.getActiveListingCount());
        body.put("lowestPrice", money(event.getLowestActivePrice()));
        if (withListings) {
            List<Map<String, Object>> listings = new ArrayList<>();
            for (Listing listing : event.getActiveListings()) {
                listings.add(listingBody(listing));
            }
            body.put("listings", listings);
        }
        return body;
    }

    private static Map<String, Object> listingBody(Listing listing) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("listingId", listing.getListingId());
        body.put("section", listing.getSection());
        body.put("row", listing.getSeatRow());
        body.put("quantity", listing.getQuantity());
        body.put("currentPrice", money(listing.getCurrentPrice()));
        body.put("hasBids", listing.hasBids());
        body.put("endTime", listing.getEndTime().toString());
        body.put("secondsLeft", listing.getSecondsLeft());
        return body;
    }

    private static String money(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        return amount.toPlainString();
    }
}
