package edu.usc.team5.dao;

import edu.usc.team5.model.Bid;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the Bids table.
 *
 * Bids are append-only: {@link #save} is the only write. Nothing updates or deletes a bid, so
 * the table doubles as the audit trail behind "who was winning when" and behind the outbid
 * notifications.
 *
 * <p>The highest bid is read from here only for display and for tests. The value a bid is
 * actually judged against is {@code Listings.current_price} on the locked row, because that is
 * the row the database serialises writes on.
 */
public class BidDAO extends BaseDAO<Bid> {

    public BidDAO() {
        super("Bids", "bid_id");
    }

    @Override
    protected Bid mapRow(ResultSet rs) throws SQLException {
        return new Bid(
            rs.getLong("bid_id"),
            rs.getInt("listing_id"),
            rs.getInt("bidder_id"),
            rs.getBigDecimal("amount"),
            getInstant(rs, "created_at"));
    }

    /** Appends a bid. Must run in the same transaction as the Listings update that accepted it. */
    public long save(Connection conn, Bid bid) throws SQLException {
        return insert(conn,
            "INSERT INTO Bids (listing_id, bidder_id, amount, created_at) VALUES (?, ?, ?, ?)",
            bid.getListingId(), bid.getBidderId(), bid.getAmount(), bid.getCreatedAt());
    }

    /** Every bid on one listing, newest first, for the bid history on the auction page. */
    public List<Bid> findByListing(int listingId) throws SQLException {
        return queryList(
            "SELECT * FROM Bids WHERE listing_id = ? ORDER BY created_at DESC, bid_id DESC",
            listingId);
    }

    /** The newest few bids on one listing, for the live feed beside the auction. */
    public List<Bid> findRecentByListing(int listingId, int limit) throws SQLException {
        return queryList(
            "SELECT * FROM Bids WHERE listing_id = ? ORDER BY created_at DESC, bid_id DESC "
            + "LIMIT " + Math.max(1, limit),
            listingId);
    }

    /** One user's bids, newest first, for their My Account page. */
    public List<Bid> findByUser(int userId) throws SQLException {
        return queryList(
            "SELECT * FROM Bids WHERE bidder_id = ? ORDER BY created_at DESC", userId);
    }

    /**
     * The winning bid on a listing, or empty if nobody has bid.
     *
     * Ties are broken by {@code created_at} (millisecond precision) and then by {@code bid_id},
     * so the earlier of two equal bids wins and the ordering never depends on row order.
     */
    public Optional<Bid> findHighest(int listingId) throws SQLException {
        return queryOne(
            "SELECT * FROM Bids WHERE listing_id = ? ORDER BY amount DESC, created_at ASC, "
            + "bid_id ASC LIMIT 1", listingId);
    }

    /** How many different people have bid on a listing. Shown on the page as "12 bidders". */
    public long countBidders(int listingId) throws SQLException {
        return queryLong("SELECT COUNT(DISTINCT bidder_id) FROM Bids WHERE listing_id = ?",
            listingId);
    }

    /**
     * Everyone who bid on a listing except {@code excludeUserId}, for the "you lost" notices
     * when an auction closes. The winner is excluded because they get a WON notice instead.
     */
    public List<Integer> findOtherBidderIds(Connection conn, int listingId, Integer excludeUserId)
            throws SQLException {
        int exclude = excludeUserId == null ? -1 : excludeUserId;
        return query(conn,
            "SELECT DISTINCT bidder_id FROM Bids WHERE listing_id = ? AND bidder_id <> ?",
            rs -> rs.getInt(1), listingId, exclude);
    }
}
