package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Event;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.util.Clock;

import java.sql.SQLException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Events: USC games on the calendar, each with the listings posted for it.
 *
 * <p>Creating an event adds a row to {@code Games}. Reading one joins that game with its
 * listings into an {@link Event}. Who is allowed to create events (admins only) is checked
 * in {@link edu.usc.team5.servlet.EventServlet}, because the role lives in the session.
 *
 * <p>Calendar months are cut at midnight USC time, not UTC. A 7:30 pm Pacific game on the
 * 31st is 03:30 UTC on the 1st, and should still appear on the 31st.
 */
public class EventService {

    /** USC's time zone. Calendar days and months start at midnight here. */
    public static final ZoneId USC_ZONE = ZoneId.of("America/Los_Angeles");

    /** Games.opponent and Games.location are VARCHAR(100). */
    public static final int MAX_NAME_LENGTH = 100;
    /** Games.description is TEXT; this keeps it to something a calendar can show. */
    public static final int MAX_DESCRIPTION_LENGTH = 1000;

    /** What an admin fills in to add a game. Times arrive as ISO-8601 strings. */
    public static class NewEvent {
        public String opponent;
        public Instant gameDate;
        public String location;
        public String description;
    }

    /** A rule the input broke. The message is shown to the user as-is. */
    public static class InvalidEventException extends Exception {
        public InvalidEventException(String message) {
            super(message);
        }
    }

    private final DatabaseManager db;

    public EventService() {
        this(new DatabaseManager());
    }

    /** For tests: pass a mock DatabaseManager. */
    public EventService(DatabaseManager db) {
        this.db = db;
    }

    // ---------------------------------------------------------------- create

    /**
     * Validates and adds a game to the calendar.
     *
     * @return the new game_id
     * @throws InvalidEventException if a field is missing, too long, in the past, or the
     *         same game is already on the calendar
     */
    public int createEvent(NewEvent input) throws InvalidEventException, SQLException {
        if (input == null) {
            throw new InvalidEventException("Please fill in the game details");
        }
        String opponent = trimOrNull(input.opponent);
        String location = trimOrNull(input.location);
        String description = trimOrNull(input.description);

        if (opponent == null) {
            throw new InvalidEventException("Opponent is required");
        }
        if (opponent.length() > MAX_NAME_LENGTH) {
            throw new InvalidEventException("Opponent must be 100 characters or fewer");
        }
        if (location == null) {
            throw new InvalidEventException("Location is required");
        }
        if (location.length() > MAX_NAME_LENGTH) {
            throw new InvalidEventException("Location must be 100 characters or fewer");
        }
        if (description != null && description.length() > MAX_DESCRIPTION_LENGTH) {
            throw new InvalidEventException("Description must be 1000 characters or fewer");
        }
        if (input.gameDate == null) {
            throw new InvalidEventException("Game date and time are required");
        }
        if (!input.gameDate.isAfter(Clock.now())) {
            throw new InvalidEventException("The game must be in the future");
        }
        if (isDuplicate(opponent, input.gameDate)) {
            throw new InvalidEventException("That game is already on the calendar");
        }
        return db.createGame(opponent, input.gameDate, location, description);
    }

    /** Same opponent at the same kickoff. Stops a double-clicked "Add game" from adding two. */
    private boolean isDuplicate(String opponent, Instant gameDate) throws SQLException {
        List<Game> sameTime = db.getGamesByRange(gameDate, gameDate.plusSeconds(1));
        for (Game game : sameTime) {
            if (game.opponent().equalsIgnoreCase(opponent)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- read

    /** One game and all of its listings, or empty if the game does not exist. */
    public Optional<Event> getEvent(int gameId) throws SQLException {
        Optional<Game> game = db.getGameById(gameId);
        if (game.isEmpty()) {
            return Optional.empty();
        }
        List<Listing> listings = db.getListingsByGame(gameId);
        return Optional.of(new Event(game.get(), listings));
    }

    /** Every game in a calendar month (USC time), earliest first, each with its listings. */
    public List<Event> getEventsInMonth(YearMonth month) throws SQLException {
        Instant from = month.atDay(1).atStartOfDay(USC_ZONE).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(USC_ZONE).toInstant();
        return withListings(db.getGamesByRange(from, to));
    }

    /** Every game from now on, earliest first, each with its listings. */
    public List<Event> getUpcomingEvents() throws SQLException {
        return withListings(db.getUpcomingGames());
    }

    private List<Event> withListings(List<Game> games) throws SQLException {
        List<Event> events = new ArrayList<>();
        for (Game game : games) {
            events.add(new Event(game, db.getListingsByGame(game.gameId())));
        }
        return events;
    }

    private static String trimOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed;
    }
}
