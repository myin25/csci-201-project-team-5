package edu.usc.team5.dao;

import edu.usc.team5.model.Bid;
import edu.usc.team5.model.EmailVerification;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.PaymentStatus;
import edu.usc.team5.model.Ticket;
import edu.usc.team5.model.Transaction;
import edu.usc.team5.model.User;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * The DatabaseManager from the Detailed Design: the single entry point for database operations.
 * Its dataSource is the connection pool in {@link Db}.
 *
 * Bids, transactions, ticket transfers, balances, notification writes and listing lookups
 * delegate to the DAOs the auction team wrote, so that SQL lives in one place. Only tables with
 * no DAO yet (Users, EmailVerifications, Games) and a few read queries are written here.
 *
 * Rules (see README): ? placeholders only, times passed as {@link Clock#now()} parameters,
 * table names exactly as in db/mysql/schema.sql, money as BigDecimal.
 */
public class DatabaseManager {

    private static final int MAX_VERIFICATION_ATTEMPTS = 5;
    private static final Duration VERIFICATION_LIFETIME = Duration.ofMinutes(10);

    private final ListingDAO listingDao = new ListingDAO();
    private final BidDAO bidDao = new BidDAO();
    private final BalanceDAO balanceDao = new BalanceDAO();
    private final TransactionDAO transactionDao = new TransactionDAO();
    private final TicketDAO ticketDao = new TicketDAO();
    private final NotificationWriteDAO notificationDao = new NotificationWriteDAO();

    // ================================================================== users

    public Optional<User> getUserById(int userId) throws SQLException {
        return queryOne("SELECT * FROM Users WHERE user_id = ?", DatabaseManager::toUser, userId);
    }

    public Optional<User> getUserByUsername(String username) throws SQLException {
        return queryOne("SELECT * FROM Users WHERE LOWER(username) = LOWER(?)",
                DatabaseManager::toUser, username);
    }

    public Optional<User> getUserByEmail(String email) throws SQLException {
        return queryOne("SELECT * FROM Users WHERE email = ?", DatabaseManager::toUser, email);
    }

    /** passwordHash must already be a BCrypt hash. Returns the new user_id. */
    public int createUser(String username, String email, String passwordHash,
                          String firstName, String lastName) throws SQLException {
        return (int) insert("INSERT INTO Users (username, email, password_hash, first_name, last_name, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", "user_id",
                username, email, passwordHash, firstName, lastName, Clock.now());
    }

    public boolean updateUser(int userId, String firstName, String lastName, String profilePicUrl)
            throws SQLException {
        return update("UPDATE Users SET first_name = ?, last_name = ?, profile_pic_url = ? WHERE user_id = ?",
                firstName, lastName, profilePicUrl, userId) > 0;
    }

    public boolean updatePassword(int userId, String passwordHash) throws SQLException {
        return update("UPDATE Users SET password_hash = ? WHERE user_id = ?", passwordHash, userId) > 0;
    }

    public boolean verifyUser(int userId) throws SQLException {
        return update("UPDATE Users SET is_verified = TRUE WHERE user_id = ?", userId) > 0;
    }

    public boolean updateLastLogin(int userId) throws SQLException {
        return update("UPDATE Users SET last_login = ? WHERE user_id = ?", Clock.now(), userId) > 0;
    }

    // ================================================================== email verification

    /** Stores the SHA-256 of the 6-digit code (never the code), valid for 10 minutes. */
    public void createVerification(String email, Integer userId, String code, EmailVerification.Type type)
            throws SQLException {
        insert("INSERT INTO EmailVerifications (email, user_id, token_hash, type, expires_at) "
                + "VALUES (?, ?, ?, ?, ?)", "verification_id",
                email, userId, sha256(code), type, Clock.now().plus(VERIFICATION_LIFETIME));
    }

    /** True (and consumes the code) if it matches the newest open one. Wrong guesses are counted. */
    public boolean validateVerification(String email, String code, EmailVerification.Type type)
            throws SQLException {
        Optional<EmailVerification> open = queryOne(
                "SELECT * FROM EmailVerifications WHERE email = ? AND type = ? AND used_at IS NULL "
                + "AND expires_at > ? ORDER BY verification_id DESC LIMIT 1",
                DatabaseManager::toVerification, email, type, Clock.now());
        if (open.isEmpty() || open.get().attempts() >= MAX_VERIFICATION_ATTEMPTS) {
            return false;
        }
        EmailVerification v = open.get();
        boolean match = MessageDigest.isEqual(v.tokenHash().getBytes(StandardCharsets.UTF_8),
                sha256(code).getBytes(StandardCharsets.UTF_8));
        if (match) {
            update("UPDATE EmailVerifications SET used_at = ? WHERE verification_id = ?",
                    Clock.now(), v.verificationId());
        } else {
            update("UPDATE EmailVerifications SET attempts = attempts + 1 WHERE verification_id = ?",
                    v.verificationId());
        }
        return match;
    }

    // ================================================================== games

    /** Adds a game to the calendar. Inputs must already be validated (EventService does it). Returns game_id. */
    public int createGame(String opponent, Instant gameDate, String location, String description)
            throws SQLException {
        return (int) insert("INSERT INTO Games (opponent, game_date, location, description) VALUES (?, ?, ?, ?)",
                "game_id", opponent, gameDate, location, description);
    }

    public List<Game> getUpcomingGames() throws SQLException {
        return queryList("SELECT * FROM Games WHERE game_date >= ? ORDER BY game_date",
                DatabaseManager::toGame, Clock.now());
    }

    public Optional<Game> getGameById(int gameId) throws SQLException {
        return queryOne("SELECT * FROM Games WHERE game_id = ?", DatabaseManager::toGame, gameId);
    }

    /** Games with from <= game_date < to. */
    public List<Game> getGamesByRange(Instant from, Instant to) throws SQLException {
        return queryList("SELECT * FROM Games WHERE game_date >= ? AND game_date < ? ORDER BY game_date",
                DatabaseManager::toGame, from, to);
    }

    // ================================================================== listings

    /** Creates the listing plus one Tickets row per seat, atomically. Returns listing_id. */
    public int createListing(Listing listing) throws SQLException {
        return Db.inTransaction(conn -> {
            BigDecimal price = listing.getStartingPrice();
            int id = (int) insert(conn,
                    "INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, starting_price, "
                    + "current_price, start_time, end_time, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')",
                    "listing_id", listing.getSellerId(), listing.getGameId(), listing.getSection(),
                    listing.getSeatRow(), listing.getQuantity(), price, price,
                    listing.getStartTime() != null ? listing.getStartTime() : Clock.now(), listing.getEndTime());
            for (int i = 0; i < listing.getQuantity(); i++) {
                insert(conn, "INSERT INTO Tickets (listing_id, owner_id, status) VALUES (?, ?, 'LISTED')",
                        "ticket_id", id, listing.getSellerId());
            }
            return id;
        });
    }

    public Optional<Listing> getListingById(int listingId) throws SQLException {
        return listingDao.find(listingId);
    }

    public List<Listing> getActiveListings() throws SQLException {
        return queryList("SELECT * FROM Listings WHERE status = 'ACTIVE' AND end_time > ? ORDER BY end_time",
                listingDao::mapRow, Clock.now());
    }

    /** Active listings whose opponent, location or section contains the keyword. */
    public List<Listing> searchListings(String keyword) throws SQLException {
        String like = "%" + keyword.toLowerCase() + "%";
        return queryList("SELECT l.* FROM Listings l JOIN Games g ON g.game_id = l.game_id "
                + "WHERE l.status = 'ACTIVE' AND l.end_time > ? AND (LOWER(g.opponent) LIKE ? "
                + "OR LOWER(g.location) LIKE ? OR LOWER(l.section) LIKE ?) ORDER BY l.end_time",
                listingDao::mapRow, Clock.now(), like, like, like);
    }

    public List<Listing> getListingsByGame(int gameId) throws SQLException {
        return queryList("SELECT * FROM Listings WHERE game_id = ? ORDER BY end_time",
                listingDao::mapRow, gameId);
    }

    public List<Listing> getListingsBySeller(int sellerId) throws SQLException {
        return queryList("SELECT * FROM Listings WHERE seller_id = ? ORDER BY end_time DESC",
                listingDao::mapRow, sellerId);
    }

    /** Edits section, row and end time of a listing that is still ACTIVE. */
    public boolean updateListing(Listing listing) throws SQLException {
        return update("UPDATE Listings SET section = ?, seat_row = ?, end_time = ? "
                + "WHERE listing_id = ? AND status = 'ACTIVE'",
                listing.getSection(), listing.getSeatRow(), listing.getEndTime(), listing.getListingId()) > 0;
    }

    // ================================================================== bidding

    /** All bids on a listing, newest first. */
    public List<Bid> getBidsByListing(int listingId) throws SQLException {
        return bidDao.findByListing(listingId);
    }

    public List<Bid> getBidsByUser(int userId) throws SQLException {
        return bidDao.findByUser(userId);
    }

    public Optional<Bid> getHighestBid(int listingId) throws SQLException {
        return bidDao.findHighest(listingId);
    }

    // ================================================================== balance and payments

    public Optional<BigDecimal> getUserBalance(int userId) throws SQLException {
        return balanceDao.find(userId);
    }

    /** Adds delta (negative to subtract). False if the user is missing or the balance would go below 0. */
    public boolean updateUserBalance(int userId, BigDecimal delta) throws SQLException {
        return Db.inTransaction(conn -> delta.signum() >= 0
                ? balanceDao.credit(conn, userId, delta) == 1
                : balanceDao.debitIfSufficient(conn, userId, delta.negate()));
    }

    /** Records a PENDING payment for a sold listing. Returns the new transaction_id. */
    public int createTransaction(int listingId, int buyerId, int sellerId, BigDecimal amount)
            throws SQLException {
        Long id = Db.inTransaction(conn -> transactionDao.create(
                conn, listingId, buyerId, sellerId, amount, PaymentStatus.PENDING, Clock.now()));
        return id.intValue();
    }

    /** Transactions where the user was buyer or seller, newest first. */
    public List<Transaction> getUserTransactions(int userId) throws SQLException {
        return transactionDao.findForUser(userId);
    }

    public boolean updatePaymentStatus(int transactionId, PaymentStatus status) throws SQLException {
        return Db.inTransaction(conn -> transactionDao.updateStatus(conn, transactionId, status) > 0);
    }

    // ================================================================== tickets

    public List<Ticket> getUserTickets(int userId) throws SQLException {
        return queryList("SELECT * FROM Tickets WHERE owner_id = ? ORDER BY ticket_id",
                DatabaseManager::toTicket, userId);
    }

    /** Gives every seat of a sold listing to the new owner. */
    public boolean transferTicket(int listingId, int newOwnerId) throws SQLException {
        return Db.inTransaction(conn -> ticketDao.transferToBuyer(conn, listingId, newOwnerId) > 0);
    }

    // ================================================================== notifications

    public long createNotification(int userId, String message, NotificationType type) throws SQLException {
        return Db.inTransaction(conn -> notificationDao.create(conn, userId, type, message, Clock.now()));
    }

    public List<Notification> getUserNotifications(int userId) throws SQLException {
        return queryList("SELECT * FROM Notifications WHERE user_id = ? "
                + "ORDER BY created_at DESC, notification_id DESC", DatabaseManager::toNotification, userId);
    }

    /** userId is checked so a user can't mark someone else's notification. */
    public boolean markNotificationRead(long notificationId, int userId) throws SQLException {
        return update("UPDATE Notifications SET is_read = TRUE WHERE notification_id = ? AND user_id = ?",
                notificationId, userId) > 0;
    }

    // ================================================================== auctions

    /** Every listing the user sold or bid on, newest first. */
    public List<Listing> getAuctionHistory(int userId) throws SQLException {
        return queryList("SELECT * FROM Listings WHERE seller_id = ? OR listing_id IN "
                + "(SELECT listing_id FROM Bids WHERE bidder_id = ?) ORDER BY end_time DESC",
                listingDao::mapRow, userId, userId);
    }

    // ================================================================== row mappers

    private static User toUser(ResultSet rs) throws SQLException {
        return new User(rs.getInt("user_id"), rs.getString("username"), rs.getString("email"),
                rs.getString("password_hash"), rs.getString("first_name"), rs.getString("last_name"),
                rs.getString("profile_pic_url"), rs.getBoolean("is_verified"),
                enumOf(rs, "role", User.Role.class), rs.getBigDecimal("balance"),
                instant(rs, "last_login"), instant(rs, "created_at"));
    }

    private static EmailVerification toVerification(ResultSet rs) throws SQLException {
        int userId = rs.getInt("user_id");
        Integer user = rs.wasNull() ? null : userId;
        return new EmailVerification(rs.getInt("verification_id"), rs.getString("email"), user,
                rs.getString("token_hash"), enumOf(rs, "type", EmailVerification.Type.class),
                rs.getInt("attempts"), instant(rs, "expires_at"), instant(rs, "used_at"));
    }

    private static Game toGame(ResultSet rs) throws SQLException {
        return new Game(rs.getInt("game_id"), rs.getString("opponent"), instant(rs, "game_date"),
                rs.getString("location"), rs.getString("description"));
    }

    private static Ticket toTicket(ResultSet rs) throws SQLException {
        return new Ticket(rs.getInt("ticket_id"), rs.getInt("listing_id"), rs.getInt("owner_id"),
                enumOf(rs, "status", Ticket.Status.class));
    }

    private static Notification toNotification(ResultSet rs) throws SQLException {
        int listingId = rs.getInt("listing_id");
        return new Notification(rs.getLong("notification_id"), rs.getInt("user_id"),
                rs.wasNull() ? null : listingId, enumOf(rs, "type", NotificationType.class),
                rs.getString("message"), rs.getBoolean("is_read"), instant(rs, "created_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static <E extends Enum<E>> E enumOf(ResultSet rs, String column, Class<E> type)
            throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : Enum.valueOf(type, value);
    }

    // ================================================================== JDBC helpers

    private <T> List<T> queryList(String sql, RowMapper<T> mapper, Object... params) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            BaseDAO.bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<T> rows = new ArrayList<>();
                while (rs.next()) {
                    rows.add(mapper.map(rs));
                }
                return rows;
            }
        }
    }

    private <T> Optional<T> queryOne(String sql, RowMapper<T> mapper, Object... params) throws SQLException {
        List<T> rows = queryList(sql, mapper, params);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private int update(String sql, Object... params) throws SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            BaseDAO.bind(ps, params);
            return ps.executeUpdate();
        }
    }

    private long insert(String sql, String idColumn, Object... params) throws SQLException {
        try (Connection conn = Db.getConnection()) {
            return insert(conn, sql, idColumn, params);
        }
    }

    /** Insert inside an existing transaction. */
    private long insert(Connection conn, String sql, String idColumn, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql, new String[] { idColumn })) {
            BaseDAO.bind(ps, params);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("INSERT returned no generated id: " + sql);
                }
                return keys.getLong(1);
            }
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
