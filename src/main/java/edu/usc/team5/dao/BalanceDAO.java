package edu.usc.team5.dao;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Reads and moves money in {@code Users.balance}.
 *
 * Deliberately narrow: this is the balance column and nothing else. The dashboard team owns
 * UserDAO and the rest of the Users table, so keeping the money operations here means the
 * auction lifecycle does not need to wait on, or collide with, that class. If the two are
 * merged later, the three methods below move across unchanged.
 *
 * <p><b>Why {@link #debitIfSufficient} looks the way it does.</b> Reading a balance, deciding
 * it is enough, then subtracting is two statements with a gap in between, and in that gap the
 * same user can win another auction. The single conditional UPDATE closes the gap: the database
 * checks the balance and subtracts in one atomic statement, and the row count tells the caller
 * whether it happened. The schema also has {@code CHECK (balance >= 0)} as a backstop.
 */
public class BalanceDAO extends BaseDAO<BigDecimal> {

    public BalanceDAO() {
        super("Users", "user_id");
    }

    @Override
    protected BigDecimal mapRow(ResultSet rs) throws SQLException {
        return rs.getBigDecimal("balance");
    }

    /** A user's balance, or empty if there is no such user. */
    public Optional<BigDecimal> find(int userId) throws SQLException {
        return queryOne("SELECT balance FROM Users WHERE user_id = ?", userId);
    }

    /** A user's balance read inside an open transaction. */
    public Optional<BigDecimal> find(Connection conn, int userId) throws SQLException {
        return queryOne(conn, "SELECT balance FROM Users WHERE user_id = ?", userId);
    }

    public Optional<BigDecimal> findForUpdate(Connection conn, int userId) throws SQLException {
        return queryOne(conn, "SELECT balance FROM Users WHERE user_id = ? FOR UPDATE", userId);
    }

    public BigDecimal heldForWinningBids(Connection conn, int userId) throws SQLException {
        return query(conn, "SELECT COALESCE(SUM(current_price), 0) FROM Listings "
            + "WHERE highest_bidder_id = ? AND status = 'ACTIVE'",
            rs -> rs.getBigDecimal(1), userId).getFirst();
    }

    /**
     * Takes {@code amount} off a user's balance, but only if the balance covers it.
     *
     * @return true if the money moved, false if the balance was too low (nothing was written)
     */
    public boolean debitIfSufficient(Connection conn, int userId, BigDecimal amount)
            throws SQLException {
        int rows = update(conn,
            "UPDATE Users SET balance = balance - ? WHERE user_id = ? AND balance >= ?",
            amount, userId, amount);
        return rows == 1;
    }

    /** Adds {@code amount} to a user's balance. Used to pay the seller. */
    public int credit(Connection conn, int userId, BigDecimal amount) throws SQLException {
        return update(conn,
            "UPDATE Users SET balance = balance + ? WHERE user_id = ?", amount, userId);
    }
}
