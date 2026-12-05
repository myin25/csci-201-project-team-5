package edu.usc.team5.dao;

import edu.usc.team5.dao.PasswordResetDAO.ResetCode;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.User;
import edu.usc.team5.util.Db;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the real SQL in UserDAO, NotificationDAO, PasswordResetDAO and DashboardDAO against a
 * real database. Same rules as BaseDAOIntegrationTest: it runs only when RUN_DB_TESTS=true and
 * a database with the schema loaded is configured, and every test rolls back what it wrote.
 * The one test that has to commit (the concurrency test) deletes its own row afterwards.
 *
 *   RUN_DB_TESTS=true mvn test
 */
class AccountDaoIntegrationTest {

    private static final Instant NOW = Instant.parse("2030-09-01T12:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(3600);
    private static final Instant EARLIER = NOW.minusSeconds(3600);

    private final UserDAO users = new UserDAO();
    private final NotificationDAO notifications = new NotificationDAO();
    private final PasswordResetDAO resets = new PasswordResetDAO();
    private final DashboardDAO dashboard = new DashboardDAO();

    @BeforeAll
    static void onlyWhenAsked() {
        assumeTrue("true".equalsIgnoreCase(System.getenv("RUN_DB_TESTS")),
                   "Set RUN_DB_TESTS=true to run database tests");
    }

    @AfterAll
    static void closePool() {
        Db.shutdown();
    }

    /** A test body that gets a connection whose changes are thrown away afterwards. */
    private interface Work {
        void run(Connection c) throws Exception;
    }

    private static void rolledBack(Work work) throws Exception {
        try (Connection c = Db.getConnection()) {
            c.setAutoCommit(false);
            try {
                work.run(c);
            } finally {
                c.rollback();
            }
        }
    }

    // ---------- row builders ----------

    private static long insert(Connection c, String idColumn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql, new String[] { idColumn })) {
            BaseDAO.bind(ps, params);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    /** Usernames get a random suffix so they never collide with rows already in the database. */
    private static int addUser(Connection c, String name, String balance) throws SQLException {
        String username = name + "_" + Long.toString(System.nanoTime() % 100_000_000L, 36);
        return (int) insert(c, "user_id",
            "INSERT INTO Users (username, email, password_hash, first_name, last_name, is_verified, balance) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
            username, username + "@usc.edu", "x".repeat(60), "Test", "User", true, new BigDecimal(balance));
    }

    private static int addGame(Connection c, String opponent) throws SQLException {
        return (int) insert(c, "game_id", "INSERT INTO Games (opponent, game_date, location) VALUES (?, ?, ?)",
            opponent, NOW.plusSeconds(86400 * 30), "LA Memorial Coliseum");
    }

    private static int addListing(Connection c, int sellerId, int gameId, String status, Instant endTime,
                                  String currentPrice, Integer highestBidderId) throws SQLException {
        return (int) insert(c, "listing_id",
            "INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, starting_price, "
            + "current_price, highest_bidder_id, start_time, end_time, status) "
            + "VALUES (?, ?, '123', '18', 1, 20.00, ?, ?, ?, ?, ?)",
            sellerId, gameId, new BigDecimal(currentPrice), highestBidderId, endTime.minusSeconds(7200),
            endTime, status);
    }

    private static void addBid(Connection c, int listingId, int bidderId, String amount) throws SQLException {
        insert(c, "bid_id", "INSERT INTO Bids (listing_id, bidder_id, amount, created_at) VALUES (?, ?, ?, ?)",
            listingId, bidderId, new BigDecimal(amount), NOW);
    }

    private static void addTransaction(Connection c, int listingId, int buyerId, int sellerId, String amount,
                                       Instant when) throws SQLException {
        insert(c, "transaction_id",
            "INSERT INTO Transactions (listing_id, buyer_id, seller_id, amount, payment_status, created_at) "
            + "VALUES (?, ?, ?, ?, 'COMPLETED', ?)",
            listingId, buyerId, sellerId, new BigDecimal(amount), when);
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void failedSettlementAppearsAsLostAndUnsold() throws Exception {
        rolledBack(c -> {
            int buyer = addUser(c, "failed_buyer", "0.00");
            int seller = addUser(c, "failed_seller", "0.00");
            int game = addGame(c, "UCLA");
            int listing = addListing(c, seller, game, "EXPIRED", EARLIER, "80.00", buyer);
            addBid(c, listing, buyer, "80.00");
            insert(c, "transaction_id",
                "INSERT INTO Transactions (listing_id, buyer_id, seller_id, amount, payment_status, created_at) "
                + "VALUES (?, ?, ?, ?, 'FAILED', ?)",
                listing, buyer, seller, new BigDecimal("80.00"), EARLIER);

            assertEquals(List.of("LOST"), dashboard.getAuctionHistory(c, buyer).stream()
                .map(row -> row.get("outcome")).toList());
            assertEquals(List.of("UNSOLD"), dashboard.getAuctionHistory(c, seller).stream()
                .map(row -> row.get("outcome")).toList());
        });
    }

    // ---------- UserDAO ----------

    @Test
    void userLookupsAndProfileUpdates() throws Exception {
        rolledBack(c -> {
            int id = addUser(c, "tommy", "100.00");
            User user = users.findById(c, id).orElseThrow();
            assertMoney("100.00", user.balance());
            assertEquals(User.Role.USER, user.role());
            assertTrue(user.verified());
            assertNull(user.profilePicUrl());

            assertEquals(id, users.findByUsername(c, user.username()).orElseThrow().userId());
            // Upper/lower case must not matter, on Postgres as well as MySQL
            assertEquals(id, users.findByUsername(c, user.username().toUpperCase()).orElseThrow().userId());
            assertEquals(id, users.findByEmail(c, user.email().toUpperCase()).orElseThrow().userId());
            assertTrue(users.findByUsername(c, "no_such_user_x").isEmpty());

            assertTrue(users.updateUsername(c, id, "renamed_" + id));
            assertTrue(users.updatePasswordHash(c, id, "y".repeat(60)));
            String picture = "data:image/png;base64," + "A".repeat(50_000); // bigger than the old VARCHAR(255)
            assertTrue(users.updateProfilePicture(c, id, picture));
            User changed = users.findById(c, id).orElseThrow();
            assertEquals("renamed_" + id, changed.username());
            assertEquals("y".repeat(60), changed.passwordHash());
            assertEquals(picture, changed.profilePicUrl());

            assertTrue(users.updateProfilePicture(c, id, null));
            assertNull(users.findById(c, id).orElseThrow().profilePicUrl());
            assertFalse(users.updateUsername(c, -1, "ghost"));
        });
    }

    @Test
    void takenUsernameFailsWithAConstraintError() throws Exception {
        rolledBack(c -> {
            int first = addUser(c, "first", "0.00");
            int second = addUser(c, "second", "0.00");
            String taken = users.findById(c, first).orElseThrow().username();
            SQLException e = assertThrows(SQLException.class, () -> users.updateUsername(c, second, taken));
            assertTrue(e.getSQLState().startsWith("23")); // AccountService turns this into a 409
        });
    }

    @Test
    void changeBalanceAddsWithdrawsAndRefusesToOverdraw() throws Exception {
        rolledBack(c -> {
            int id = addUser(c, "tommy", "100.00");
            assertMoney("125.50", users.changeBalance(c, id, new BigDecimal("25.50"), false));
            assertMoney("25.50", users.changeBalance(c, id, new BigDecimal("-100.00"), true));
            InsufficientFundsException e = assertThrows(InsufficientFundsException.class,
                () -> users.changeBalance(c, id, new BigDecimal("-25.51"), true));
            assertMoney("25.50", e.getAvailable());
            assertMoney("0.00", users.changeBalance(c, id, new BigDecimal("-25.50"), true));
            assertMoney("0.00", users.findById(c, id).orElseThrow().balance());
        });
    }

    @Test
    void moneyHeldForWinningBidsCannotBeWithdrawn() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "100.00");
            int seller = addUser(c, "seller", "0.00");
            int rival = addUser(c, "rival", "500.00");
            int game = addGame(c, "UCLA");
            addListing(c, seller, game, "ACTIVE", LATER, "70.00", tommy);   // tommy is winning: held
            addListing(c, seller, game, "ACTIVE", LATER, "55.00", rival);   // tommy was outbid: not held
            addListing(c, seller, game, "SOLD", EARLIER, "40.00", tommy);   // finished: not held
            addListing(c, seller, game, "ACTIVE", LATER, "20.00", null);    // no bids

            assertMoney("70.00", users.getHeldAmount(c, tommy));
            assertMoney("55.00", users.getHeldAmount(c, rival));
            assertMoney("0.00", users.getHeldAmount(c, seller));
            assertThrows(InsufficientFundsException.class,
                () -> users.changeBalance(c, tommy, new BigDecimal("-30.01"), true));
            assertMoney("70.00", users.changeBalance(c, tommy, new BigDecimal("-30.00"), true));
        });
    }

    @Test
    void twentyWithdrawalsAtOnceNeverOverdraw() throws Exception {
        // White box: changeBalance locks the user's row (SELECT ... FOR UPDATE). Without the lock
        // several threads would all read $100 and all succeed. Only 10 withdrawals of $10 fit.
        int id = Db.inTransaction(c -> addUser(c, "racer", "100.00"));
        try {
            ExecutorService pool = Executors.newFixedThreadPool(8);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger succeeded = new AtomicInteger();
            AtomicInteger refused = new AtomicInteger();
            for (int i = 0; i < 20; i++) {
                pool.submit(() -> {
                    start.await();
                    try {
                        users.withdrawFunds(id, new BigDecimal("10.00"));
                        succeeded.incrementAndGet();
                    } catch (InsufficientFundsException expected) {
                        refused.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
            assertEquals(10, succeeded.get());
            assertEquals(10, refused.get());
            assertMoney("0.00", users.findById(id).orElseThrow().balance());
        } finally {
            Db.inTransaction(c -> users.update(c, "DELETE FROM Users WHERE user_id = ?", id));
        }
    }

    // ---------- NotificationDAO ----------

    @Test
    void notificationsSaveListAndMarkRead() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "0.00");
            int dmitrii = addUser(c, "dmitrii", "0.00");
            int listing = addListing(c, dmitrii, addGame(c, "UCLA"), "ACTIVE", LATER, "20.00", null);

            // every type must be accepted by the schema's ENUM / CHECK
            for (NotificationType type : NotificationType.values()) {
                notifications.create(c, tommy, type, null, "Test " + type);
            }
            Notification last = notifications.create(c, tommy, NotificationType.OUTBID, listing,
                "'); DROP TABLE Notifications; -- <script>alert(1)</script>");
            notifications.create(c, dmitrii, NotificationType.SOLD, null, "for dmitrii");

            List<Notification> unread = notifications.findUnread(c, tommy);
            assertEquals(NotificationType.values().length + 1, unread.size());
            assertEquals(last.notificationId(), unread.get(0).notificationId()); // newest first
            assertEquals(Integer.valueOf(listing), unread.get(0).listingId());
            assertEquals("'); DROP TABLE Notifications; -- <script>alert(1)</script>", unread.get(0).message());
            assertNull(unread.get(1).listingId());
            assertFalse(unread.get(0).read());
            assertEquals(unread.size(), notifications.countUnread(c, tommy));

            assertFalse(notifications.markRead(c, last.notificationId(), dmitrii)); // not his
            assertTrue(notifications.markRead(c, last.notificationId(), tommy));
            assertEquals(unread.size() - 1, notifications.countUnread(c, tommy));
            assertEquals(3, notifications.findRecent(c, tommy, 3).size());
            assertTrue(notifications.findRecent(c, tommy, 3).get(0).read());

            assertEquals(unread.size() - 1, notifications.markAllRead(c, tommy));
            assertEquals(0, notifications.countUnread(c, tommy));
            assertEquals(1, notifications.countUnread(c, dmitrii)); // untouched
        });
    }

    @Test
    void aMessageOf255CharactersFits() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "0.00");
            notifications.create(c, tommy, NotificationType.WON, null, "x".repeat(255));
            assertEquals(255, notifications.findUnread(c, tommy).get(0).message().length());
        });
    }

    // ---------- PasswordResetDAO ----------

    @Test
    void resetCodesReplaceCountAttemptsAndRetire() throws Exception {
        rolledBack(c -> {
            int id = addUser(c, "tommy", "0.00");
            String email = users.findById(c, id).orElseThrow().email();
            Instant expires = NOW.plusSeconds(600);
            // a sign-up code for the same email must be left alone
            insert(c, "verification_id",
                "INSERT INTO EmailVerifications (email, user_id, token_hash, type, expires_at) "
                + "VALUES (?, ?, ?, 'SIGNUP', ?)", email, id, "s".repeat(64), expires);

            assertTrue(resets.findUnused(c, email).isEmpty());
            resets.replaceCode(c, email, id, "a".repeat(64), expires);
            resets.replaceCode(c, email, id, "b".repeat(64), expires);

            ResetCode code = resets.findUnused(c, email).orElseThrow();
            assertEquals("b".repeat(64), code.tokenHash()); // only the newest remains
            assertEquals(expires, code.expiresAt());
            assertEquals(0, code.attempts());

            assertTrue(resets.useAttempt(c, code.verificationId(), 2));
            assertTrue(resets.useAttempt(c, code.verificationId(), 2));
            assertFalse(resets.useAttempt(c, code.verificationId(), 2)); // no guesses left
            assertEquals(2, resets.findUnused(c, email).orElseThrow().attempts());

            resets.markUsed(c, code.verificationId(), NOW);
            assertTrue(resets.findUnused(c, email).isEmpty());
            assertEquals(1, resets.queryLong(c,
                "SELECT COUNT(*) FROM EmailVerifications WHERE email = ? AND type = 'SIGNUP'", email));
        });
    }

    // ---------- DashboardDAO ----------

    @Test
    void newUserHasAnEmptyDashboard() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "0.00");
            assertTrue(dashboard.getCurrentBids(c, tommy).isEmpty());
            assertTrue(dashboard.getCurrentListings(c, tommy).isEmpty());
            assertTrue(dashboard.getQueueStatus(c, tommy).isEmpty());
            assertTrue(dashboard.getAuctionHistory(c, tommy).isEmpty());
        });
    }

    @Test
    void currentListingsShowOnlyMyActiveOnes() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "0.00");
            int dmitrii = addUser(c, "dmitrii", "500.00");
            int makani = addUser(c, "makani", "500.00");
            int game = addGame(c, "Notre Dame");
            int withBids = addListing(c, tommy, game, "ACTIVE", LATER.plusSeconds(60), "45.00", makani);
            addBid(c, withBids, dmitrii, "30.00");
            addBid(c, withBids, makani, "45.00");
            int noBids = addListing(c, tommy, game, "ACTIVE", LATER, "20.00", null);
            addListing(c, tommy, game, "SOLD", EARLIER, "20.00", null);     // finished: not current
            addListing(c, dmitrii, game, "ACTIVE", LATER, "20.00", null);   // someone else's

            List<Map<String, Object>> rows = dashboard.getCurrentListings(c, tommy);
            assertEquals(2, rows.size());
            assertEquals(noBids, rows.get(0).get("listingId"));             // ends soonest first
            assertEquals(false, rows.get(0).get("hasBids"));
            assertEquals(0, rows.get(0).get("bidCount"));
            assertEquals(withBids, rows.get(1).get("listingId"));
            assertEquals(true, rows.get(1).get("hasBids"));
            assertEquals(2, rows.get(1).get("bidCount"));
            assertMoney("45.00", (BigDecimal) rows.get(1).get("currentPrice"));
            assertMoney("20.00", (BigDecimal) rows.get(1).get("startingPrice"));
            assertEquals("USC vs Notre Dame", rows.get(1).get("gameName"));
            assertEquals("123", rows.get(1).get("section"));
            assertEquals("18", rows.get(1).get("row"));
            assertEquals(1, rows.get(1).get("quantity"));
            assertEquals(LATER.plusSeconds(60), rows.get(1).get("endTime"));
            assertEquals("ACTIVE", rows.get(1).get("status"));
        });
    }

    @Test
    void currentBidsSayWhetherIAmLeading() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "500.00");
            int dmitrii = addUser(c, "dmitrii", "0.00");
            int makani = addUser(c, "makani", "500.00");
            int game = addGame(c, "UCLA");
            int winning = addListing(c, dmitrii, game, "ACTIVE", LATER, "40.00", tommy);
            addBid(c, winning, makani, "25.00");
            addBid(c, winning, tommy, "30.00");
            addBid(c, winning, tommy, "40.00");                              // two bids, still one row
            int losing = addListing(c, dmitrii, game, "ACTIVE", LATER.plusSeconds(60), "60.00", makani);
            addBid(c, losing, tommy, "50.00");
            addBid(c, losing, makani, "60.00");
            int over = addListing(c, dmitrii, game, "SOLD", EARLIER, "70.00", tommy);
            addBid(c, over, tommy, "70.00");                                 // finished: not current

            List<Map<String, Object>> rows = dashboard.getCurrentBids(c, tommy);
            assertEquals(2, rows.size());
            assertEquals(winning, rows.get(0).get("listingId"));
            assertMoney("40.00", (BigDecimal) rows.get(0).get("myBid"));
            assertEquals(true, rows.get(0).get("leading"));
            assertEquals(losing, rows.get(1).get("listingId"));
            assertMoney("50.00", (BigDecimal) rows.get(1).get("myBid"));
            assertMoney("60.00", (BigDecimal) rows.get(1).get("currentPrice"));
            assertEquals(false, rows.get(1).get("leading"));
        });
    }

    @Test
    void queueStatusShowsOnlyWhereIAmStillWaiting() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "0.00");
            int dmitrii = addUser(c, "dmitrii", "0.00");
            int game = addGame(c, "UCLA");
            String sql = "INSERT INTO AuctionQueue (listing_id, user_id, position, joined_at, status) VALUES (?, ?, ?, ?, ?)";
            int waiting = addListing(c, dmitrii, game, "ACTIVE", LATER, "20.00", null);
            insert(c, "queue_id", sql, waiting, tommy, 4, NOW, "WAITING");
            insert(c, "queue_id", sql, waiting, dmitrii, 5, NOW, "WAITING");  // someone else
            int admitted = addListing(c, dmitrii, game, "ACTIVE", LATER, "20.00", null);
            insert(c, "queue_id", sql, admitted, tommy, 1, NOW, "ADMITTED");  // already let in
            int left = addListing(c, dmitrii, game, "ACTIVE", LATER, "20.00", null);
            insert(c, "queue_id", sql, left, tommy, 2, NOW, "LEFT");
            int over = addListing(c, dmitrii, game, "EXPIRED", EARLIER, "20.00", null);
            insert(c, "queue_id", sql, over, tommy, 1, NOW, "WAITING");       // auction is over

            List<Map<String, Object>> rows = dashboard.getQueueStatus(c, tommy);
            assertEquals(1, rows.size());
            assertEquals(waiting, rows.get(0).get("listingId"));
            assertEquals(4, rows.get(0).get("position"));
            assertEquals(NOW, rows.get(0).get("joinedAt"));
        });
    }

    @Test
    void historyLabelsWonSoldLostAndUnsoldNewestFirst() throws Exception {
        rolledBack(c -> {
            int tommy = addUser(c, "tommy", "500.00");
            int dmitrii = addUser(c, "dmitrii", "500.00");
            int makani = addUser(c, "makani", "500.00");
            int game = addGame(c, "Oregon");

            int won = addListing(c, dmitrii, game, "SOLD", NOW.minusSeconds(400), "80.00", tommy);
            addBid(c, won, tommy, "80.00");
            addTransaction(c, won, tommy, dmitrii, "80.00", NOW.minusSeconds(400));

            int sold = addListing(c, tommy, game, "SOLD", NOW.minusSeconds(300), "65.00", makani);
            addBid(c, sold, makani, "65.00");
            addTransaction(c, sold, makani, tommy, "65.00", NOW.minusSeconds(300));

            int lost = addListing(c, dmitrii, game, "SOLD", NOW.minusSeconds(200), "90.00", makani);
            addBid(c, lost, tommy, "30.00");
            addBid(c, lost, tommy, "35.00");
            addBid(c, lost, makani, "90.00");
            addTransaction(c, lost, makani, dmitrii, "90.00", NOW.minusSeconds(200));

            int unsold = addListing(c, tommy, game, "EXPIRED", NOW.minusSeconds(100), "20.00", null);

            int running = addListing(c, dmitrii, game, "ACTIVE", LATER, "10.00", tommy);
            addBid(c, running, tommy, "10.00");                              // not history yet

            List<Map<String, Object>> rows = dashboard.getAuctionHistory(c, tommy);
            assertEquals(4, rows.size());

            assertEquals("UNSOLD", rows.get(0).get("outcome"));
            assertEquals(unsold, rows.get(0).get("listingId"));
            assertNull(rows.get(0).get("amount"));

            assertEquals("LOST", rows.get(1).get("outcome"));
            assertEquals(lost, rows.get(1).get("listingId"));
            assertMoney("35.00", (BigDecimal) rows.get(1).get("amount"));    // my best bid

            assertEquals("SOLD", rows.get(2).get("outcome"));
            assertEquals(sold, rows.get(2).get("listingId"));
            assertMoney("65.00", (BigDecimal) rows.get(2).get("amount"));
            assertEquals("COMPLETED", rows.get(2).get("paymentStatus"));

            assertEquals("WON", rows.get(3).get("outcome"));
            assertEquals(won, rows.get(3).get("listingId"));
            assertMoney("80.00", (BigDecimal) rows.get(3).get("amount"));
            assertEquals(NOW.minusSeconds(400), rows.get(3).get("date"));

            // other people's views of the same auctions
            assertEquals(1, dashboard.getAuctionHistory(c, makani).stream()
                .filter(r -> r.get("outcome").equals("WON") && r.get("listingId").equals(lost)).count());
            assertTrue(dashboard.getAuctionHistory(c, addUser(c, "bystander", "0.00")).isEmpty());
        });
    }
}
