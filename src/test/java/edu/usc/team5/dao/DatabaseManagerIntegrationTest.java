package edu.usc.team5.dao;

import edu.usc.team5.model.EmailVerification;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.PaymentStatus;
import edu.usc.team5.model.Ticket;
import edu.usc.team5.model.Transaction;
import edu.usc.team5.model.User;
import edu.usc.team5.util.Db;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Exercises DatabaseManager against a real MySQL/Postgres database. Runs only when
 * RUN_DB_TESTS=true and the schema is loaded.
 *
 *   RUN_DB_TESTS=true mvn test -Dtest=DatabaseManagerIntegrationTest
 *
 * DatabaseManager commits each call, so this test cannot roll back. Instead every row it
 * creates is deleted in {@link #cleanUp()}.
 */
class DatabaseManagerIntegrationTest {

    private static final String FAKE_BCRYPT = "x".repeat(60); // Users.password_hash is CHAR(60)

    private final DatabaseManager db = new DatabaseManager();
    private String username;
    private String email;
    private String otherEmail;

    @BeforeAll
    static void onlyWhenAsked() {
        assumeTrue("true".equalsIgnoreCase(System.getenv("RUN_DB_TESTS")),
                   "Set RUN_DB_TESTS=true to run database tests");
    }

    @AfterAll
    static void closePool() {
        Db.shutdown();
    }

    @BeforeEach
    void uniqueNames() {
        String suffix = Long.toString(System.nanoTime());
        username = "dbm" + suffix.substring(Math.max(0, suffix.length() - 12));
        email = username + "@usc.edu";
        otherEmail = username + "2@usc.edu";
    }

    @AfterEach
    void cleanUp() throws SQLException {
        String likeUser = "dbm%";
        String likeEmail = "dbm%@usc.edu";
        run("DELETE FROM Tickets WHERE owner_id IN (SELECT user_id FROM Users WHERE username LIKE ?)", likeUser);
        run("DELETE FROM Notifications WHERE user_id IN (SELECT user_id FROM Users WHERE username LIKE ?)", likeUser);
        run("DELETE FROM Transactions WHERE buyer_id IN (SELECT user_id FROM Users WHERE username LIKE ?)", likeUser);
        run("DELETE FROM Bids WHERE bidder_id IN (SELECT user_id FROM Users WHERE username LIKE ?)", likeUser);
        run("DELETE FROM Listings WHERE seller_id IN (SELECT user_id FROM Users WHERE username LIKE ?)", likeUser);
        run("DELETE FROM EmailVerifications WHERE email LIKE ?", likeEmail);
        run("DELETE FROM Users WHERE username LIKE ?", likeUser);
        run("DELETE FROM Games WHERE opponent = ?", "DBM Test U");
    }

    private static void run(String sql, String param) throws SQLException {
        try (Connection c = Db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, param);
            ps.executeUpdate();
        }
    }

    private int newUser() throws SQLException {
        return db.createUser(username, email, FAKE_BCRYPT, "Test", "User");
    }

    private int newGame(Instant date) throws SQLException {
        try (Connection c = Db.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO Games (opponent, game_date, location) VALUES (?, ?, ?)",
                     new String[] { "game_id" })) {
            ps.setString(1, "DBM Test U");
            ps.setObject(2, java.time.LocalDateTime.ofInstant(date, java.time.ZoneOffset.UTC));
            ps.setString(3, "Coliseum");
            ps.executeUpdate();
            try (var keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getInt(1);
            }
        }
    }

    @Test
    void userRoundTrip() throws SQLException {
        int id = newUser();
        assertTrue(id > 0);

        User byId = db.getUserById(id).orElseThrow();
        assertEquals(username, byId.username());
        assertEquals(email, byId.email());
        assertFalse(byId.verified());
        assertEquals(User.Role.USER, byId.role());
        assertEquals(0, new BigDecimal("1000.00").compareTo(byId.balance()));
        assertTrue(db.getUserByUsername(username).isPresent());
        assertTrue(db.getUserByEmail(email).isPresent());
        assertTrue(db.getUserById(-1).isEmpty());

        assertTrue(db.verifyUser(id));
        assertTrue(db.getUserById(id).orElseThrow().verified());

        assertTrue(db.updateUser(id, "New", "Name", "http://pic"));
        assertEquals("New", db.getUserById(id).orElseThrow().firstName());

        assertTrue(db.updatePassword(id, "y".repeat(60)));
        assertEquals("y".repeat(60), db.getUserById(id).orElseThrow().passwordHash());

        assertTrue(db.updateLastLogin(id));
        assertTrue(db.getUserById(id).orElseThrow().lastLogin() != null);
    }

    @Test
    void balanceCannotGoNegative() throws SQLException {
        int id = newUser();
        assertTrue(db.updateUserBalance(id, new BigDecimal("-50")));
        assertEquals(0, new BigDecimal("950.00").compareTo(db.getUserBalance(id).orElseThrow()));

        assertFalse(db.updateUserBalance(id, new BigDecimal("-5000")));
        assertEquals(0, new BigDecimal("950.00").compareTo(db.getUserBalance(id).orElseThrow()));
    }

    @Test
    void verificationCodeWorksOnceAndWrongGuessesFail() throws SQLException {
        db.createVerification(email, null, "123456", EmailVerification.Type.SIGNUP);

        assertFalse(db.validateVerification(email, "000000", EmailVerification.Type.SIGNUP));
        assertFalse(db.validateVerification(email, "123456", EmailVerification.Type.PASSWORD_RESET));
        assertTrue(db.validateVerification(email, "123456", EmailVerification.Type.SIGNUP));
        // already used
        assertFalse(db.validateVerification(email, "123456", EmailVerification.Type.SIGNUP));
    }

    @Test
    void listingCreatesTicketsAndAppearsInQueries() throws SQLException {
        int seller = newUser();
        Instant now = Instant.now();
        int gameId = newGame(now.plus(30, ChronoUnit.DAYS));

        Listing draft = new Listing(0, seller, gameId, "101", "A", 3, new BigDecimal("40.00"),
                null, null, null, now.plus(7, ChronoUnit.DAYS), null);
        int listingId = db.createListing(draft);

        Listing saved = db.getListingById(listingId).orElseThrow();
        assertEquals(ListingStatus.ACTIVE, saved.getStatus());
        assertEquals(0, new BigDecimal("40.00").compareTo(saved.getCurrentPrice()));
        assertEquals(null, saved.getHighestBidderId());

        List<Ticket> tickets = db.getUserTickets(seller);
        assertEquals(3, tickets.size());

        assertTrue(db.getActiveListings().stream().anyMatch(l -> l.getListingId() == listingId));
        assertTrue(db.searchListings("dbm test").stream().anyMatch(l -> l.getListingId() == listingId));
        assertEquals(1, db.getListingsByGame(gameId).size());
        assertEquals(1, db.getListingsBySeller(seller).size());
        assertEquals(1, db.getAuctionHistory(seller).size());
        assertTrue(db.getBidsByListing(listingId).isEmpty());
        assertTrue(db.getHighestBid(listingId).isEmpty());

        assertTrue(db.updateListing(new Listing(listingId, seller, gameId, "202", "B", 3,
                null, null, null, null, now.plus(8, ChronoUnit.DAYS), null)));
        assertEquals("202", db.getListingById(listingId).orElseThrow().getSection());

        assertTrue(db.getUpcomingGames().stream().anyMatch(g -> g.gameId() == gameId));
        Game game = db.getGameById(gameId).orElseThrow();
        assertEquals("DBM Test U", game.opponent());
        assertTrue(db.getGamesByRange(now, now.plus(60, ChronoUnit.DAYS))
                .stream().anyMatch(g -> g.gameId() == gameId));
    }

    @Test
    void transactionTicketTransferAndNotifications() throws SQLException {
        int seller = newUser();
        username = username + "b";
        email = otherEmail;
        int buyer = newUser();
        Instant now = Instant.now();
        int gameId = newGame(now.plus(30, ChronoUnit.DAYS));
        int listingId = db.createListing(new Listing(0, seller, gameId, "101", "A", 2,
                new BigDecimal("40.00"), null, null, null, now.plus(7, ChronoUnit.DAYS), null));

        int txId = db.createTransaction(listingId, buyer, seller, new BigDecimal("55.00"));
        List<Transaction> txs = db.getUserTransactions(buyer);
        assertEquals(1, txs.size());
        assertEquals(PaymentStatus.PENDING, txs.get(0).paymentStatus());
        assertTrue(db.updatePaymentStatus(txId, PaymentStatus.COMPLETED));
        assertEquals(PaymentStatus.COMPLETED, db.getUserTransactions(seller).get(0).paymentStatus());

        assertTrue(db.transferTicket(listingId, buyer));
        assertEquals(2, db.getUserTickets(buyer).size());
        assertEquals(0, db.getUserTickets(seller).size());
        assertEquals(Ticket.Status.TRANSFERRED, db.getUserTickets(buyer).get(0).status());

        long nid = db.createNotification(buyer, "You won", NotificationType.WON);
        List<Notification> notes = db.getUserNotifications(buyer);
        assertEquals(1, notes.size());
        assertFalse(notes.get(0).read());
        assertFalse(db.markNotificationRead(nid, seller)); // someone else's
        assertTrue(db.markNotificationRead(nid, buyer));
        assertTrue(db.getUserNotifications(buyer).get(0).read());
    }
}