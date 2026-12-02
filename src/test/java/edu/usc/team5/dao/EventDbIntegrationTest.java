package edu.usc.team5.dao;

import edu.usc.team5.model.Event;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.EventService;
import edu.usc.team5.service.EventService.InvalidEventException;
import edu.usc.team5.service.EventService.NewEvent;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * createGame and EventService against a real database (MySQL or Postgres).
 *
 * <p>Skipped unless {@code RUN_DB_TESTS=true}. Everything a test creates is deleted afterwards
 * by its exact id, so it can never touch rows that existed before the test ran.
 */
class EventDbIntegrationTest {

    private final DatabaseManager db = new DatabaseManager();
    private final EventService events = new EventService(db);

    private final List<Integer> gameIds = new ArrayList<>();
    private final List<Integer> userIds = new ArrayList<>();
    private final List<Integer> listingIds = new ArrayList<>();

    @BeforeAll
    static void onlyWhenAsked() {
        assumeTrue("true".equalsIgnoreCase(System.getenv("RUN_DB_TESTS")),
                   "Set RUN_DB_TESTS=true to run database tests");
    }

    @AfterAll
    static void closePool() {
        Db.shutdown();
    }

    @AfterEach
    void deleteWhatThisTestMade() throws SQLException {
        for (int id : listingIds) {
            run("DELETE FROM Tickets WHERE listing_id = ?", id);
            run("DELETE FROM Listings WHERE listing_id = ?", id);
        }
        for (int id : gameIds) {
            run("DELETE FROM Listings WHERE game_id = ?", id);
            run("DELETE FROM Games WHERE game_id = ?", id);
        }
        for (int id : userIds) {
            run("DELETE FROM Users WHERE user_id = ?", id);
        }
    }

    private static void run(String sql, Object... params) throws SQLException {
        try (Connection conn = Db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            BaseDAO.bind(ps, params);
            ps.executeUpdate();
        }
    }

    /** Whole seconds, because MySQL DATETIME drops the fraction. */
    private static Instant inDays(int days) {
        return Clock.now().plus(Duration.ofDays(days)).truncatedTo(ChronoUnit.SECONDS);
    }

    private int newGame(String opponent, Instant date) throws Exception {
        NewEvent input = new NewEvent();
        input.opponent = opponent;
        input.gameDate = date;
        input.location = "LA Memorial Coliseum";
        input.description = "test game";
        int id = events.createEvent(input);
        gameIds.add(id);
        return id;
    }

    @Test
    void createdGameCanBeReadBack() throws Exception {
        Instant kickoff = inDays(30);
        int id = newGame("EventTest Opponent", kickoff);

        Game game = db.getGameById(id).orElseThrow();
        assertEquals("EventTest Opponent", game.opponent());
        assertEquals(kickoff, game.gameDate());
        assertEquals("LA Memorial Coliseum", game.location());
        assertEquals("test game", game.description());
    }

    @Test
    void sameGameTwiceIsRefused() throws Exception {
        Instant kickoff = inDays(31);
        newGame("EventTest Twice", kickoff);
        assertThrows(InvalidEventException.class, () -> newGame("EventTest Twice", kickoff));
    }

    @Test
    void eventComesWithItsListings() throws Exception {
        int gameId = newGame("EventTest Listings", inDays(32));
        String suffix = Long.toString(System.nanoTime() % 1_000_000_000L);
        int sellerId = db.createUser("evt" + suffix, "evt" + suffix + "@usc.edu", "x".repeat(60), "Event", "Tester");
        userIds.add(sellerId);
        BigDecimal price = new BigDecimal("42.50");
        int listingId = db.createListing(new Listing(0, sellerId, gameId, "25", "10", 2, price, price, null,
            Clock.now(), inDays(1), ListingStatus.ACTIVE));
        listingIds.add(listingId);

        Event event = events.getEvent(gameId).orElseThrow();
        assertEquals(1, event.getActiveListingCount());
        assertEquals(0, new BigDecimal("42.50").compareTo(event.getLowestActivePrice()));
        assertEquals(listingId, event.getActiveListings().get(0).getListingId());
    }

    @Test
    void lateNightGameStaysInItsPacificMonth() throws Exception {
        // 11:30 pm Pacific on the last day of a month is already the 1st in UTC.
        // It must show up in the month it is played in, not the next one.
        YearMonth month = YearMonth.from(inDays(60).atZone(EventService.USC_ZONE));
        Instant lateNight = month.atEndOfMonth().atTime(23, 30).atZone(EventService.USC_ZONE).toInstant();
        int id = newGame("EventTest Late", lateNight);

        boolean inPlayedMonth = events.getEventsInMonth(month).stream()
            .anyMatch(e -> e.getGame().gameId() == id);
        boolean inNextMonth = events.getEventsInMonth(month.plusMonths(1)).stream()
            .anyMatch(e -> e.getGame().gameId() == id);
        assertTrue(inPlayedMonth, "should be in " + month);
        assertTrue(!inNextMonth, "should not be in " + month.plusMonths(1));
    }
}
