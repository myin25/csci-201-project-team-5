package edu.usc.team5.dao;

import edu.usc.team5.model.PaymentStatus;
import edu.usc.team5.model.Transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the Transactions table: one row per listing that sold.
 *
 * Written only by the auction closer, inside the same transaction that moves the listing out of
 * ACTIVE. {@code listing_id} is UNIQUE, so a duplicate close attempt fails loudly at the
 * database instead of paying a seller twice.
 */
public class TransactionDAO extends BaseDAO<Transaction> {

    public TransactionDAO() {
        super("Transactions", "transaction_id");
    }

    @Override
    protected Transaction mapRow(ResultSet rs) throws SQLException {
        return new Transaction(
            rs.getInt("transaction_id"),
            rs.getInt("listing_id"),
            rs.getInt("buyer_id"),
            rs.getInt("seller_id"),
            rs.getBigDecimal("amount"),
            getEnum(rs, "payment_status", PaymentStatus.class),
            getInstant(rs, "created_at"));
    }

    /** Records a sale. Starts PENDING; the closer then settles it one way or the other. */
    public long create(Connection conn, int listingId, int buyerId, int sellerId,
                       BigDecimal amount, PaymentStatus status, Instant now) throws SQLException {
        return insert(conn,
            "INSERT INTO Transactions (listing_id, buyer_id, seller_id, amount, payment_status, "
            + "created_at) VALUES (?, ?, ?, ?, ?, ?)",
            listingId, buyerId, sellerId, amount, status, now);
    }

    /** Settles a pending sale as COMPLETED or FAILED. */
    public int updateStatus(Connection conn, long transactionId, PaymentStatus status)
            throws SQLException {
        return update(conn,
            "UPDATE Transactions SET payment_status = ? WHERE transaction_id = ?",
            status, transactionId);
    }

    /** The sale for one listing, if it sold. */
    public Optional<Transaction> findByListing(int listingId) throws SQLException {
        return queryOne("SELECT * FROM Transactions WHERE listing_id = ?", listingId);
    }

    /** Everything a user bought or sold, newest first, for their auction history. */
    public List<Transaction> findForUser(int userId) throws SQLException {
        return queryList(
            "SELECT * FROM Transactions WHERE buyer_id = ? OR seller_id = ? "
            + "ORDER BY created_at DESC", userId, userId);
    }
}
