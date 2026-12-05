package edu.usc.team5.service;

import edu.usc.team5.dao.AuctionParticipantDAO;
import edu.usc.team5.dao.AuctionQueueDAO;
import edu.usc.team5.dao.BalanceDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.TicketDAO;
import edu.usc.team5.dao.TransactionDAO;
import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.BidRejection;
import edu.usc.team5.model.BidResult;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Two people bidding the same amount at the same instant, against a real database.
 *
 * This is the one test a mock cannot replace. {@code BidServiceTest} proves that given a
 * particular locked row the right decision comes out; only a real database can prove that the
 * {@code SELECT ... FOR UPDATE} actually serialises two threads, because the serialising is
 * done by the database and not by any Java code we could stand in for.
 *
 * <p>From the testing plan: "if multiple users bid in the same moment, only one bid is accepted
 * as highest and everyone sees the result", and "100 simulated users bid on the same listing at
 * the same time".
 *
 * <p>Runs only when asked, like the other database test:
 *
 * <pre>
 * RUN_DB_TESTS=true mvn test
 * </pre>
 *
 * <p>Unlike the rollback-based tests, this one has to commit: two transactions cannot race each
 * other if neither is ever visible to the other. So it creates its own game, users and listing,
 * runs the race, and deletes everything it made in a finally block. Every row it writes is
 * tagged with the run's own timestamp, so a failed cleanup leaves rows that are obvious rather
 * than rows that look like real data.
 */
class BidConcurrencyIntegrationTest {

    /** Unique across runs, so two people running the tests at once do not collide. */
    private static final String TAG = "cctest-" + System.currentTimeMillis();

    private final ListingDAO listingDao = new ListingDAO();
    private final BidService bidService = new BidService();

    @BeforeAll
    static void onlyWhenAsked() {
        assumeTrue("true".equalsIgnoreCase(System.getenv("RUN_DB_TESTS")),
            "Set RUN_DB_TESTS=true to run database tests");
    }

    @AfterAll
    static void closePool() {
        Db.shutdown();
    }

    // ---------------------------------------------------------------- the race

    @Test
    @DisplayName("two bids of the same amount at the same instant: exactly one wins")
    void simultaneousEqualBidsLeaveOneWinner() throws Exception {
        Fixture fixture = createFixture(Duration.ofHours(1));
        try {
            List<BidResult> results = bidTogether(fixture, new BigDecimal("60.00"),
                new BigDecimal("60.00"));

            long accepted = results.stream().filter(BidResult::accepted).count();
            assertEquals(1, accepted, "exactly one of two equal bids may win");

            BidResult loser = results.stream().filter(r -> !r.accepted()).findFirst().orElseThrow();
            assertSame(BidRejection.TOO_LOW, loser.rejection(),
                "the loser is told why, rather than silently failing");

            // And the database agrees with whoever was told they won.
            BidResult winner = results.stream().filter(BidResult::accepted).findFirst()
                .orElseThrow();
            Listing after = listingDao.find(fixture.listingId).orElseThrow();
            assertEquals(new BigDecimal("60.00"), after.getCurrentPrice());
            assertEquals(winner.highestBidderId(), after.getHighestBidderId());
            assertEquals(1, countBids(fixture.listingId), "one bid row, not two");
        } finally {
            cleanUp(fixture);
        }
    }

    @Test
    @DisplayName("a higher bid and a lower bid at the same instant: the higher one wins")
    void simultaneousUnequalBidsLeaveTheHigherOne() throws Exception {
        Fixture fixture = createFixture(Duration.ofHours(1));
        try {
            List<BidResult> results = bidTogether(fixture, new BigDecimal("60.00"),
                new BigDecimal("90.00"));

            Listing after = listingDao.find(fixture.listingId).orElseThrow();
            // Either order of arrival is fine, but the end state is not: $90 must be winning.
            // If $60 arrived second it loses as too low; if it arrived first it is outbid.
            assertEquals(new BigDecimal("90.00"), after.getCurrentPrice());
            assertTrue(results.stream().anyMatch(BidResult::accepted));
            assertTrue(countBids(fixture.listingId) <= 2);
        } finally {
            cleanUp(fixture);
        }
    }

    @Test
    @DisplayName("fifty bidders at once leave one winner and a consistent price")
    void manySimultaneousBidders() throws Exception {
        // The requirements cap an auction at 100 bidders; fifty is enough to show the lock
        // holds under contention without making the test slow.
        int bidderCount = 50;
        Fixture fixture = createFixture(Duration.ofHours(1), bidderCount);
        try {
            CyclicBarrier gate = new CyclicBarrier(bidderCount);
            ExecutorService pool = Executors.newFixedThreadPool(bidderCount);
            List<Callable<BidResult>> tasks = new ArrayList<>();
            for (int i = 0; i < bidderCount; i++) {
                int bidderId = fixture.bidderIds.get(i);
                // Everyone bids a different amount, so there is a single correct winner.
                BigDecimal amount = new BigDecimal("60.00").add(new BigDecimal(i));
                tasks.add(() -> {
                    gate.await(20, TimeUnit.SECONDS);
                    return bidService.placeBid(bidderId, fixture.listingId, amount);
                });
            }

            List<Future<BidResult>> futures = pool.invokeAll(tasks, 60, TimeUnit.SECONDS);
            pool.shutdown();

            int accepted = 0;
            for (Future<BidResult> future : futures) {
                if (future.get().accepted()) {
                    accepted++;
                }
            }
            assertTrue(accepted >= 1, "at least the highest bid must have been accepted");

            Listing after = listingDao.find(fixture.listingId).orElseThrow();
            BigDecimal highest = new BigDecimal("60.00").add(new BigDecimal(bidderCount - 1));
            assertEquals(highest, after.getCurrentPrice(),
                "the highest bid placed is the price, whatever order they arrived in");
            assertEquals(fixture.bidderIds.get(bidderCount - 1), after.getHighestBidderId());
            // Every accepted bid wrote exactly one row, and no rejected bid wrote any.
            assertEquals(accepted, countBids(fixture.listingId));
        } finally {
            cleanUp(fixture);
        }
    }

    // ---------------------------------------------------------------- the anti-snipe rule

    @Test
    @DisplayName("a bid in the last seconds pushes the end time out in the database")
    void lateBidExtendsTheStoredEndTime() throws Exception {
        Fixture fixture = createFixture(Duration.ofSeconds(30));
        try {
            Instant before = Clock.now();
            BidResult result = bidService.placeBid(fixture.bidderIds.get(0), fixture.listingId,
                new BigDecimal("60.00"));

            assertTrue(result.accepted());
            assertTrue(result.endTimeExtended());

            Listing after = listingDao.find(fixture.listingId).orElseThrow();
            // The stored end time, not just the returned one: this is what the closer job reads.
            assertTrue(after.getEndTime().isAfter(before.plus(Duration.ofSeconds(170))),
                "end time moved out to roughly three minutes from now, was " + after.getEndTime());
        } finally {
            cleanUp(fixture);
        }
    }

    @Test
    @DisplayName("a bid on an auction whose end time has passed is refused by the database path")
    void expiredAuctionRefusesBids() throws Exception {
        Fixture fixture = createFixture(Duration.ofSeconds(-60));
        try {
            BidResult result = bidService.placeBid(fixture.bidderIds.get(0), fixture.listingId,
                new BigDecimal("60.00"));

            assertSame(BidRejection.AUCTION_ENDED, result.rejection());
            assertEquals(0, countBids(fixture.listingId), "nothing was written");
        } finally {
            cleanUp(fixture);
        }
    }

    @Test
    void simultaneousBidsByOneUserShareTheSameAvailableBalance() throws Exception {
        Fixture fixture = createFixture(Duration.ofHours(1));
        int bidderId = fixture.bidderIds.getFirst();
        int secondGame = 0;
        int secondListing = 0;
        try {
            try (Connection conn = Db.getConnection()) {
                exec(conn, "UPDATE Users SET balance = 100 WHERE user_id = ?", bidderId);
                secondGame = (int) insert(conn,
                    "INSERT INTO Games (opponent, game_date, location) VALUES (?, ?, ?)",
                    "other-" + TAG, utc(Clock.now().plus(Duration.ofDays(31))), "Coliseum");
                secondListing = (int) insert(conn,
                    "INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, "
                    + "starting_price, current_price, start_time, end_time, status) "
                    + "SELECT seller_id, ?, section, seat_row, quantity, starting_price, current_price, "
                    + "start_time, end_time, status FROM Listings WHERE listing_id = ?",
                    secondGame, fixture.listingId);
            }

            int otherListing = secondListing;
            CyclicBarrier gate = new CyclicBarrier(2);
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<BidResult> first = pool.submit(() -> {
                    gate.await(20, TimeUnit.SECONDS);
                    return bidService.placeBid(bidderId, fixture.listingId, new BigDecimal("80.00"));
                });
                Future<BidResult> second = pool.submit(() -> {
                    gate.await(20, TimeUnit.SECONDS);
                    return bidService.placeBid(bidderId, otherListing, new BigDecimal("80.00"));
                });
                List<BidResult> results = List.of(first.get(30, TimeUnit.SECONDS),
                    second.get(30, TimeUnit.SECONDS));
                assertEquals(1, results.stream().filter(BidResult::accepted).count());
                assertSame(BidRejection.INSUFFICIENT_BALANCE,
                    results.stream().filter(result -> !result.accepted()).findFirst().orElseThrow().rejection());
            }
        } finally {
            try (Connection conn = Db.getConnection()) {
                if (secondListing != 0) {
                    deleteListing(conn, secondListing);
                }
                if (secondGame != 0) {
                    exec(conn, "DELETE FROM Games WHERE game_id = ?", secondGame);
                }
            } finally {
                cleanUp(fixture);
            }
        }
    }

    @Test
    void otherTabHeartbeatsKeepTheSeatAndQueuePositionUntilTheyStop() throws Exception {
        Fixture fixture = createFixture(Duration.ofHours(1));
        int seated = fixture.bidderIds.get(0);
        int waiting = fixture.bidderIds.get(1);
        Instant now = Clock.now();
        AuctionRoomService rooms = new AuctionRoomService();
        try {
            Db.inTransaction(conn -> {
                listingDao.findForUpdate(conn, fixture.listingId);
                new AuctionParticipantDAO().add(conn, fixture.listingId, seated, now);
                new AuctionQueueDAO().enqueue(conn, fixture.listingId, waiting, now);
                return null;
            });

            Clock.setFixed(now.plusSeconds(45));
            rooms.heartbeat(fixture.listingId, seated);
            rooms.heartbeat(fixture.listingId, waiting);
            Clock.setFixed(now.plusSeconds(65));
            rooms.sweepIdleSeats();

            assertTrue(rooms.seatFor(fixture.listingId, seated).admitted());
            assertEquals(1, rooms.seatFor(fixture.listingId, waiting).position());

            Clock.setFixed(now.plusSeconds(110));
            rooms.sweepIdleSeats();
            assertFalse(rooms.seatFor(fixture.listingId, seated).admitted());
            assertEquals(0, rooms.seatFor(fixture.listingId, waiting).position());
        } finally {
            Clock.reset();
            cleanUp(fixture);
        }
    }

    @Test
    void missingTicketRollsBackSettlementAndARepairedListingCanSettle() throws Exception {
        Fixture fixture = createFixture(Duration.ofSeconds(-60));
        int winner = fixture.bidderIds.getFirst();
        AuctionCloserService closer = new AuctionCloserService();
        BalanceDAO balances = new BalanceDAO();
        TransactionDAO transactions = new TransactionDAO();
        BigDecimal price = new BigDecimal("80.00");
        try {
            try (Connection conn = Db.getConnection()) {
                exec(conn, "UPDATE Listings SET highest_bidder_id = ?, current_price = ? WHERE listing_id = ?",
                    winner, price, fixture.listingId);
                insert(conn, "INSERT INTO Bids (listing_id, bidder_id, amount, created_at) VALUES (?, ?, ?, ?)",
                    fixture.listingId, winner, price, utc(Clock.now().minusSeconds(120)));
            }
            BigDecimal before = balances.find(winner).orElseThrow();
            BigDecimal sellerBefore = balances.find(fixture.sellerId).orElseThrow();

            assertThrows(SQLException.class, () -> closer.closeListing(fixture.listingId));
            assertEquals(before, balances.find(winner).orElseThrow());
            assertEquals(sellerBefore, balances.find(fixture.sellerId).orElseThrow());
            assertTrue(transactions.findByListing(fixture.listingId).isEmpty());
            assertEquals(ListingStatus.ACTIVE, listingDao.find(fixture.listingId).orElseThrow().getStatus());

            try (Connection conn = Db.getConnection()) {
                insert(conn, "INSERT INTO Tickets (listing_id, owner_id, status) VALUES (?, ?, 'LISTED')",
                    fixture.listingId, fixture.sellerId);
            }
            assertEquals(AuctionOutcome.Ending.SOLD, closer.closeListing(fixture.listingId).ending());
            assertEquals(before.subtract(price), balances.find(winner).orElseThrow());
            assertEquals(sellerBefore.add(price), balances.find(fixture.sellerId).orElseThrow());
            assertEquals(1, new TicketDAO().findOwnedBy(winner).size());
        } finally {
            cleanUp(fixture);
        }
    }

    @Test
    void simultaneousDepositsCannotExceedTheBalanceCap() throws Exception {
        Fixture fixture = createFixture(Duration.ofHours(1));
        int user = fixture.bidderIds.getFirst();
        try {
            try (Connection conn = Db.getConnection()) {
                exec(conn, "UPDATE Users SET balance = 999950.00 WHERE user_id = ?", user);
            }
            AccountService accounts = new AccountService();
            CyclicBarrier gate = new CyclicBarrier(2);
            Callable<Boolean> deposit = () -> {
                gate.await(20, TimeUnit.SECONDS);
                try {
                    accounts.addFunds(user, new BigDecimal("50.00"));
                    return true;
                } catch (ApiException e) {
                    assertEquals(400, e.getStatus());
                    return false;
                }
            };

            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<Boolean> first = pool.submit(deposit);
                Future<Boolean> second = pool.submit(deposit);
                assertTrue(first.get(30, TimeUnit.SECONDS) ^ second.get(30, TimeUnit.SECONDS));
            }
            assertEquals(AccountService.MAX_BALANCE, new BalanceDAO().find(user).orElseThrow());
        } finally {
            cleanUp(fixture);
        }
    }

    // ---------------------------------------------------------------- running two bids at once

    /** Runs two bids that are released at the same instant, and returns both results. */
    private List<BidResult> bidTogether(Fixture fixture, BigDecimal first, BigDecimal second)
            throws Exception {
        CyclicBarrier gate = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<BidResult> one = pool.submit(() -> {
                gate.await(20, TimeUnit.SECONDS);
                return bidService.placeBid(fixture.bidderIds.get(0), fixture.listingId, first);
            });
            Future<BidResult> two = pool.submit(() -> {
                gate.await(20, TimeUnit.SECONDS);
                return bidService.placeBid(fixture.bidderIds.get(1), fixture.listingId, second);
            });
            return List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- fixture

    /** The rows one test created, so they can all be deleted again. */
    private record Fixture(int gameId, int sellerId, List<Integer> bidderIds, int listingId) {}

    private Fixture createFixture(Duration untilEnd) throws SQLException {
        return createFixture(untilEnd, 2);
    }

    /**
     * Creates and commits a game, a seller, {@code bidderCount} funded bidders and one active
     * listing. Committed on purpose: concurrent transactions can only race rows they can see.
     */
    private Fixture createFixture(Duration untilEnd, int bidderCount) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            Instant now = Clock.now();
            int gameId = (int) insert(conn,
                "INSERT INTO Games (opponent, game_date, location) VALUES (?, ?, ?)",
                "game-" + TAG, utc(now.plus(Duration.ofDays(30))), "Coliseum");

            int sellerId = createUser(conn, "s");
            List<Integer> bidderIds = new ArrayList<>();
            for (int i = 0; i < bidderCount; i++) {
                bidderIds.add(createUser(conn, "b" + i));
            }

            int listingId = (int) insert(conn,
                "INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, "
                + "starting_price, current_price, start_time, end_time, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')",
                sellerId, gameId, "12B", "4", 1, new BigDecimal("50.00"),
                new BigDecimal("50.00"), utc(now.minus(Duration.ofHours(1))),
                utc(now.plus(untilEnd)));

            return new Fixture(gameId, sellerId, bidderIds, listingId);
        }
    }

    /** A verified user with enough balance to bid, named so it cannot clash with real data. */
    private int createUser(Connection conn, String suffix) throws SQLException {
        // The tag is 30 characters at most so it fits the username column.
        String name = ("t" + suffix + TAG.substring(TAG.length() - 10)).replace("-", "_");
        return (int) insert(conn,
            "INSERT INTO Users (username, email, password_hash, first_name, last_name, "
            + "is_verified, role, balance) VALUES (?, ?, ?, ?, ?, ?, 'USER', ?)",
            name, name + "@usc.edu", "x".repeat(60), "Test", "User", true,
            new BigDecimal("100000.00"));
    }

    /**
     * Deletes everything the test created, children before parents so the foreign keys hold.
     * Runs in a finally block, so a failing assertion still leaves the database clean.
     */
    private void cleanUp(Fixture fixture) {
        try (Connection conn = Db.getConnection()) {
            List<Integer> users = new ArrayList<>(fixture.bidderIds);
            users.add(fixture.sellerId);

            for (int userId : users) {
                exec(conn, "DELETE FROM Notifications WHERE user_id = ?", userId);
            }
            deleteListing(conn, fixture.listingId);
            for (int userId : users) {
                exec(conn, "DELETE FROM Users WHERE user_id = ?", userId);
            }
            exec(conn, "DELETE FROM Games WHERE game_id = ?", fixture.gameId);
        } catch (SQLException e) {
            // Reported rather than thrown: a cleanup failure must not hide the real result of
            // the test. Rows are tagged with this run, so leftovers are easy to spot.
            System.err.println("Could not clean up " + TAG + ": " + e.getMessage());
        }
    }

    private void deleteListing(Connection conn, int listingId) throws SQLException {
        exec(conn, "DELETE FROM AuctionParticipants WHERE listing_id = ?", listingId);
        exec(conn, "DELETE FROM AuctionQueue WHERE listing_id = ?", listingId);
        exec(conn, "DELETE FROM Bids WHERE listing_id = ?", listingId);
        exec(conn, "DELETE FROM Transactions WHERE listing_id = ?", listingId);
        exec(conn, "DELETE FROM Tickets WHERE listing_id = ?", listingId);
        exec(conn, "DELETE FROM Listings WHERE listing_id = ?", listingId);
    }

    private long countBids(int listingId) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT COUNT(*) FROM Bids WHERE listing_id = ?")) {
            ps.setInt(1, listingId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    // ---------------------------------------------------------------- tiny JDBC helpers

    private static long insert(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(ps, params);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("no generated key from: " + sql);
                }
                return keys.getLong(1);
            }
        }
    }

    private static void exec(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }

    /** Times go in as UTC date-times, the same way BaseDAO writes them. */
    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
