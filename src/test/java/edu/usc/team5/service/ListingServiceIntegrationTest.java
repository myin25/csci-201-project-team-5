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

class ListingServiceIntegrationTest {

    private final DatabaseManager db = new DatabaseManager();
    private final ListingService service = new ListingService(db);

    private int sellerId;
    private int gameId;
    private int listingId;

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

    @Test
    void listingIsCreatedWithTickets() throws Exception {

        String username = "test_" +
            UUID.randomUUID().toString().substring(0, 8);

        sellerId = db.createUser(
            username,
            username + "@usc.edu",
            "x".repeat(60),
            "Test",
            "Seller"
        );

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
        input.quantity = 2;
        input.startingPrice = new BigDecimal("50.00");
        input.endTime = now.plusSeconds(3600);

        listingId = service.createListing(sellerId, input);

        assertTrue(listingId > 0);

        Listing saved = db.getListingById(listingId)
            .orElseThrow();

        assertEquals(sellerId, saved.getSellerId());
        assertEquals(gameId, saved.getGameId());
        assertEquals("101", saved.getSection());
        assertEquals("A", saved.getSeatRow());
        assertEquals(2, saved.getQuantity());

        assertEquals(0,
            new BigDecimal("50.00")
                .compareTo(saved.getStartingPrice()));

        assertEquals(0,
            saved.getStartingPrice()
                .compareTo(saved.getCurrentPrice()));

        assertEquals(ListingStatus.ACTIVE, saved.getStatus());
        assertNull(saved.getHighestBidderId());

        assertEquals(2, db.getUserTickets(sellerId).size());

        assertTrue(db.getListingsByGame(gameId)
            .stream()
            .anyMatch(l -> l.getListingId() == listingId));
    }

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

    private void delete(String sql, int id) throws SQLException {

        try (Connection c = Db.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {

            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    @AfterAll
    static void closePool() {
        Db.shutdown();
    }
}