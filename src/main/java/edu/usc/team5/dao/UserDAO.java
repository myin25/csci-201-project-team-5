package edu.usc.team5.dao;

import edu.usc.team5.model.User;
import edu.usc.team5.util.Db;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;

/**
 * SQL for the Users table: lookups, the profile fields a user can edit, and the balance.
 * Creating users, verifying email and recording logins belong to the sign-up and login code,
 * which can add those methods here.
 */
public class UserDAO extends BaseDAO<User> {
    private final BalanceDAO balances = new BalanceDAO();


    public UserDAO() {
        super("Users", "user_id");
    }

    public boolean isVerified(Connection conn, int userId) throws SQLException {
        return queryLong(conn, "SELECT COUNT(*) FROM Users WHERE user_id = ? AND is_verified = TRUE",
            userId) == 1;
    }

    @Override
    protected User mapRow(ResultSet rs) throws SQLException {
        return new User(
            rs.getInt("user_id"),
            rs.getString("username"),
            rs.getString("email"),
            rs.getString("password_hash"),
            rs.getString("first_name"),
            rs.getString("last_name"),
            rs.getString("profile_pic_url"),
            rs.getBoolean("is_verified"),
            getEnum(rs, "role", User.Role.class),
            rs.getBigDecimal("balance"),
            getInstant(rs, "last_login"),
            getInstant(rs, "created_at"));
    }

    public Optional<User> findByUsername(String username) throws SQLException {
        try (Connection conn = getConnection()) {
            return findByUsername(conn, username);
        }
    }

    /**
     * Finds a user ignoring upper/lower case, so "Tommy" and "tommy" are the same account.
     * MySQL compares this way on its own, but Postgres (production) does not, so it is spelled
     * out with LOWER() to behave the same on both.
     */
    public Optional<User> findByUsername(Connection conn, String username) throws SQLException {
        return queryOne(conn, "SELECT * FROM Users WHERE LOWER(username) = LOWER(?)", username);
    }

    /** Email match ignores upper and lower case. */
    public Optional<User> findByEmail(String email) throws SQLException {
        try (Connection conn = getConnection()) {
            return findByEmail(conn, email);
        }
    }

    public Optional<User> findByEmail(Connection conn, String email) throws SQLException {
        return queryOne(conn, "SELECT * FROM Users WHERE LOWER(email) = LOWER(?)", email);
    }

    /**
     * Returns false if no such user. If the name is taken, the UNIQUE constraint makes this
     * throw a SQLException whose SQLState starts with "23".
     */
    public boolean updateUsername(int userId, String username) throws SQLException {
        try (Connection conn = getConnection()) {
            return updateUsername(conn, userId, username);
        }
    }

    public boolean updateUsername(Connection conn, int userId, String username) throws SQLException {
        return update(conn, "UPDATE Users SET username = ? WHERE user_id = ?", username, userId) == 1;
    }

    /** Pass null to remove the picture. */
    public boolean updateProfilePicture(int userId, String dataUrl) throws SQLException {
        try (Connection conn = getConnection()) {
            return updateProfilePicture(conn, userId, dataUrl);
        }
    }

    public boolean updateProfilePicture(Connection conn, int userId, String dataUrl) throws SQLException {
        return update(conn, "UPDATE Users SET profile_pic_url = ? WHERE user_id = ?", dataUrl, userId) == 1;
    }

    public boolean updatePasswordHash(int userId, String passwordHash) throws SQLException {
        try (Connection conn = getConnection()) {
            return updatePasswordHash(conn, userId, passwordHash);
        }
    }

    public boolean updatePasswordHash(Connection conn, int userId, String passwordHash) throws SQLException {
        return update(conn, "UPDATE Users SET password_hash = ? WHERE user_id = ?", passwordHash, userId) == 1;
    }

    /** Called by signup inside the same transaction that consumes its verification code. */
    public User createVerified(Connection conn, String username, String email, String passwordHash,
            String firstName, String lastName, Instant now) throws SQLException {
        long id = insert(conn,
            "INSERT INTO Users (username, email, password_hash, first_name, last_name, "
            + "is_verified, role, last_login) VALUES (?, ?, ?, ?, ?, ?, 'USER', ?)",
            username, email, passwordHash, firstName, lastName, true, now);
        return findById(conn, id).orElseThrow(() -> new SQLException("Created user could not be read"));
    }

    /** Records the time of a successful login, shown on the account page. */
    public boolean updateLastLogin(int userId, Instant when) throws SQLException {
        return update("UPDATE Users SET last_login = ? WHERE user_id = ?", when, userId) == 1;
    }

    /**
     * Money the user has promised to auctions: the total current price of the active listings
     * where they are the highest bidder. This much has to stay in the account so the winner can
     * pay when the auction closes.
     */
    public BigDecimal getHeldAmount(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return getHeldAmount(conn, userId);
        }
    }

    public BigDecimal getHeldAmount(Connection conn, int userId) throws SQLException {
        return balances.heldForWinningBids(conn, userId);
    }

    /** Deposits funds only if the resulting balance fits within the cap. */
    public Optional<BigDecimal> addFunds(int userId, BigDecimal amount, BigDecimal cap)
            throws SQLException {
        return Db.inTransaction(conn -> {
            int changed = update(conn, "UPDATE Users SET balance = balance + ? "
                + "WHERE user_id = ? AND balance + ? <= ?", amount, userId, amount, cap);
            return changed == 1 ? balances.find(conn, userId) : Optional.empty();
        });
    }

    /**
     * Takes money out and returns the new balance.
     *
     * @throws InsufficientFundsException if the amount is more than the balance minus the money
     *         held for auctions the user is winning
     */
    public BigDecimal withdrawFunds(int userId, BigDecimal amount) throws SQLException {
        return Db.inTransaction(conn -> changeBalance(conn, userId, amount.negate(), true));
    }

    /**
     * Changes the balance by {@code delta} (negative to take money out). Call inside
     * {@code Db.inTransaction}. The SELECT ... FOR UPDATE locks the user's row until the
     * transaction ends, so two requests at the same moment (two tabs, or a withdrawal racing
     * an auction payout) cannot both read the old balance.
     *
     * @param keepHeldFunds if true, refuse to dip into money held for winning bids
     */
    public BigDecimal changeBalance(Connection conn, int userId, BigDecimal delta, boolean keepHeldFunds)
            throws SQLException {
        BigDecimal current = balances.findForUpdate(conn, userId)
            .orElseThrow(() -> new SQLException("No user with id " + userId));
        if (keepHeldFunds) {
            BigDecimal available = current.subtract(getHeldAmount(conn, userId)).max(BigDecimal.ZERO);
            if (delta.negate().compareTo(available) > 0) {
                throw new InsufficientFundsException(available);
            }
        }
        BigDecimal updated = current.add(delta);
        update(conn, "UPDATE Users SET balance = ? WHERE user_id = ?", updated, userId);
        return updated;
    }
}
