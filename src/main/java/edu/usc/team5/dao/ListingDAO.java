package edu.usc.team5.dao;

import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the Listings table.
 *
 * The listing team owns creating and searching listings. The methods here are the ones the
 * auction lifecycle needs: locking a listing so two bids cannot both win, moving the price and
 * the end time, finding auctions whose clock has run out, and marking one finished.
 *
 * <p><b>Why {@link #findForUpdate} exists.</b> Two students tapping "Bid" in the same second
 * produce two Tomcat threads running the same read-then-write. Read the row normally and both
 * threads see the old price, both think they won, and the second write silently overwrites the
 * first. {@code SELECT ... FOR UPDATE} makes the database hand the row to one thread at a time
 * for the rest of the transaction, so the second thread reads the bid the first one wrote and
 * correctly rejects itself as too low. Both MySQL (InnoDB) and Postgres support it.
 */
public class ListingDAO extends BaseDAO<Listing> {

    public ListingDAO() {
        super("Listings", "listing_id");
    }

    @Override
    protected Listing mapRow(ResultSet rs) throws SQLException {
        return new Listing(
            rs.getInt("listing_id"),
            rs.getInt("seller_id"),
            rs.getInt("game_id"),
            rs.getString("section"),
            rs.getString("seat_row"),
            rs.getInt("quantity"),
            rs.getBigDecimal("starting_price"),
            rs.getBigDecimal("current_price"),
            getNullableInt(rs, "highest_bidder_id"),
            getInstant(rs, "start_time"),
            getInstant(rs, "end_time"),
            getEnum(rs, "status", ListingStatus.class));
    }

    /** Reads one listing without locking it. For display only; never decide a bid on this. */
    public Optional<Listing> find(int listingId) throws SQLException {
        return findById(listingId);
    }

    /**
     * Reads one listing and holds a write lock on the row until the surrounding transaction
     * ends. Every caller must already be inside {@link edu.usc.team5.util.Db#inTransaction},
     * or the lock is released immediately and buys nothing.
     */
    public Optional<Listing> findForUpdate(Connection conn, int listingId) throws SQLException {
        return queryOne(conn,
            "SELECT * FROM Listings WHERE listing_id = ? FOR UPDATE", listingId);
    }

    /**
     * Records a winning bid on a locked listing: new price, new leader, and the end time the
     * anti-snipe rule worked out.
     *
     * <p>The WHERE clause repeats the checks the service already made against the locked row.
     * That is deliberate belt and braces: if a future caller forgets the lock, the UPDATE still
     * refuses to lower a price or to touch a closed auction, and returns 0 instead.
     *
     * @return 1 when the bid was applied, 0 when it was not (treat as "lost the race")
     */
    public int applyBid(Connection conn, int listingId, int bidderId, BigDecimal amount,
                        Instant newEndTime) throws SQLException {
        return update(conn,
            "UPDATE Listings SET current_price = ?, highest_bidder_id = ?, end_time = ? "
            + "WHERE listing_id = ? AND status = 'ACTIVE' AND current_price <= ?",
            amount, bidderId, newEndTime, listingId, amount);
    }

    /**
     * Ids of auctions that are still ACTIVE but whose end time has passed, oldest first.
     *
     * @param limit how many to take in one pass, so one sweep cannot hold locks on thousands of
     *              rows at once
     */
    public List<Integer> findDueForClosing(Instant now, int limit) throws SQLException {
        try (Connection conn = getConnection()) {
            return query(conn,
                "SELECT listing_id FROM Listings WHERE status = 'ACTIVE' AND end_time <= ? "
                + "ORDER BY end_time LIMIT " + Math.max(1, limit),
                rs -> rs.getInt(1), now);
        }
    }

    public boolean hasWinningBidForGame(Connection conn, int userId, int gameId) throws SQLException {
        return queryLong(conn, "SELECT COUNT(*) FROM Listings "
            + "WHERE highest_bidder_id = ? AND game_id = ? AND status = 'ACTIVE'",
            userId, gameId) > 0;
    }

    public Instant gameKickoff(Connection conn, int gameId) throws SQLException {
        List<Instant> rows = query(conn, "SELECT game_date FROM Games WHERE game_id = ?",
            rs -> getInstant(rs, "game_date"), gameId);
        if (rows.isEmpty()) {
            throw new SQLException("Missing game " + gameId);
        }
        return rows.getFirst();
    }

    /**
     * Moves a listing out of ACTIVE. Returns 0 if it had already left, which is how callers
     * detect that another thread closed it first.
     */
    public int finish(Connection conn, int listingId, ListingStatus status) throws SQLException {
        if (status == ListingStatus.ACTIVE) {
            throw new IllegalArgumentException("finish() moves a listing out of ACTIVE");
        }
        return update(conn,
            "UPDATE Listings SET status = ? WHERE listing_id = ? AND status = 'ACTIVE'",
            status, listingId);
    }

    /** Every listing a user is currently winning, for their dashboard. */
    public List<Listing> findWinningFor(int userId) throws SQLException {
        return queryList(
            "SELECT * FROM Listings WHERE highest_bidder_id = ? AND status = 'ACTIVE' "
            + "ORDER BY end_time", userId);
    }
}
