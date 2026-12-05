package edu.usc.team5.dao;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * SQL for the Tickets table: one row per seat, owned by the seller until the auction settles.
 *
 * The listing team creates these rows when a listing is created (a listing with quantity 4 gets
 * four rows). The auction closer moves them: to the winner when the sale completes, back to the
 * seller when nobody bid or the winner could not pay.
 *
 * <p>Both methods are keyed on {@code listing_id}, so they move every seat in a listing
 * together. Half-transferred tickets would be worse than none.
 */
public class TicketDAO extends BaseDAO<Integer> {

    public TicketDAO() {
        super("Tickets", "ticket_id");
    }

    @Override
    protected Integer mapRow(ResultSet rs) throws SQLException {
        return rs.getInt("ticket_id");
    }

    /**
     * Hands every ticket in a listing to the buyer and marks them TRANSFERRED.
     *
     * @return how many seats moved
     */
    public int transferToBuyer(Connection conn, int listingId, int buyerId) throws SQLException {
        return update(conn,
            "UPDATE Tickets SET owner_id = ?, status = 'TRANSFERRED' WHERE listing_id = ?",
            buyerId, listingId);
    }

    /** Transfers tickets that are still listed by this seller. Settlement expects exactly one. */
    public int transferListedTicket(Connection conn, int listingId, int sellerId, int buyerId)
            throws SQLException {
        return update(conn, "UPDATE Tickets SET owner_id = ?, status = 'TRANSFERRED' "
            + "WHERE listing_id = ? AND owner_id = ? AND status = 'LISTED'",
            buyerId, listingId, sellerId);
    }

    /** Marks every ticket in a listing RETURNED and leaves it with the seller. */
    public int returnToSeller(Connection conn, int listingId, int sellerId) throws SQLException {
        return update(conn,
            "UPDATE Tickets SET owner_id = ?, status = 'RETURNED' WHERE listing_id = ?",
            sellerId, listingId);
    }

    /** The tickets a user owns, for their My Account page. */
    public List<Integer> findOwnedBy(int userId) throws SQLException {
        return queryList(
            "SELECT ticket_id FROM Tickets WHERE owner_id = ? AND status = 'TRANSFERRED'",
            userId);
    }

    /**
     * How many tickets a user already holds for one game. Backs the "one ticket per game"
     * rule in the high-level requirements, which bidding checks before accepting a bid.
     */
    public long countOwnedForGame(Connection conn, int userId, int gameId) throws SQLException {
        return queryLong(conn,
            "SELECT COUNT(*) FROM Tickets t JOIN Listings l ON t.listing_id = l.listing_id "
            + "WHERE t.owner_id = ? AND t.status = 'TRANSFERRED' AND l.game_id = ?",
            userId, gameId);
    }
}
