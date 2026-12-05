package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.ListingService.NewListing;
import edu.usc.team5.util.Db;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Listing creation against a real MySQL database.
 *
 * <p>Unlike ListingServiceTest, DatabaseManager is not mocked here.
 * The test checks that a listing and its associated tickets are actually
 * saved and can be retrieved from the database.
 *
 * <p>Skipped unless {@code RUN_DB_TESTS=true}. The connection must point
 * to {@code ticket_auction_test} to avoid modifying the application's
 * regular database. Records created by the test are deleted afterwards
 * using their generated IDs.
 */
class ListingServiceIntegrationTest {

    private final DatabaseManager db = new DatabaseManager();
    private final ListingService service =
        new ListingService(db, org.mockito.Mockito.mock(NotificationService.class));

    private int sellerId;
    private int gameId;
    private int listingId;

    /** Database tests must be explicitly enabled and use the test database. */
    @BeforeAll
    static void checkTestDatabase() throws SQLException {

        assumeTrue(
            "true".equalsIgnoreCase(System.getenv("RUN_DB_TESTS")),
            "Set RUN_DB_TESTS=true to run database tests"
        );

        try (Connection c = Db.getConnection()) {
            assertEquals("ticket_auction_test", c.getCatalog(),
                "Integration tests must use the test database");
        }
    }

    // ---------------------------------------------------------------- create

    /**
     * A valid listing is saved with its tickets and initial auction state,
     * and can be retrieved alongside the game it belongs to.
     */
    @Test
    void listingIsCreatedWithTickets() throws Exception {

        // Use a unique username so repeated test runs do not conflict.
        String username = "test_" +
            UUID.randomUUID().toString().substring(0, 8);

        sellerId = db.createUser(
            username,
            username + "@usc.edu",
            "x".repeat(60),
            "Test",
            "Seller"
        );
        db.verifyUser(sellerId);

        // The game starts tomorrow, leaving enough time for a valid auction.
        Instant now = Instant.now();

        gameId = db.createGame(
            "Integration Test UCLA",
            now.plusSeconds(86400),
            "Coliseum",
            "Temporary test game"
        );

        NewListing input = new NewListing();
        input.gameId = gameId;
        input.section = "101";
        input.seatRow = "A";
        input.quantity = 1;
        input.startingPrice = new BigDecimal("50.00");
        input.endTime = now.plusSeconds(3600);

        listingId = service.createListing(sellerId, input);

        assertTrue(listingId > 0);

        // Read the listing back from the database to verify what was saved.
        Listing saved = db.getListingById(listingId)
            .orElseThrow();

        assertEquals(sellerId, saved.getSellerId());
        assertEquals(gameId, saved.getGameId());
        assertEquals("101", saved.getSection());
        assertEquals("A", saved.getSeatRow());
        assertEquals(1, saved.getQuantity());

        // Compare monetary values numerically, regardless of decimal scale.
        assertEquals(0,
            new BigDecimal("50.00")
                .compareTo(saved.getStartingPrice()));

        // Before the first bid, the current price equals the starting price.
        assertEquals(0,
            saved.getStartingPrice()
                .compareTo(saved.getCurrentPrice()));

        assertEquals(ListingStatus.ACTIVE, saved.getStatus());
        assertNull(saved.getHighestBidderId());

        // The listing creates one ticket owned by the seller.
        assertEquals(1, db.getUserTickets(sellerId).size());

        // The listing must also be retrievable through its associated game,
        // which is how the calendar retrieves listings for an event.
        assertTrue(db.getListingsByGame(gameId)
            .stream()
            .anyMatch(l -> l.getListingId() == listingId));
    }

    // ---------------------------------------------------------------- cleanup

    /**
     * Deletes only the records created by this test.
     *
     * Tickets are deleted before their listing, and the listing before
     * its game and seller, to respect foreign key dependencies.
     */
    @AfterEach
    void cleanUp() throws SQLException {

        if (listingId > 0) {
            delete("DELETE FROM Tickets WHERE listing_id = ?",
                listingId);

            delete("DELETE FROM Listings WHERE listing_id = ?",
                listingId);
        }

        if (gameId > 0) {
            delete("DELETE FROM Games WHERE game_id = ?",
                gameId);
        }

        if (sellerId > 0) {
            delete("DELETE FROM Users WHERE user_id = ?",
                sellerId);
        }
    }

    /** Executes a cleanup statement using the generated ID of a test record. */
    private void delete(String sql, int id) throws SQLException {

        try (Connection c = Db.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {

            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    /** Releases the database connection pool after the tests finish. */
    @AfterAll
    static void closePool() {
        Db.shutdown();
    }
}
