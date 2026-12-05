package edu.usc.team5.dao;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

/**
 * SQL for the AuctionParticipants table: who currently holds a bidding seat in an auction.
 *
 * An auction is capped at {@code AuctionRoomService.MAX_PARTICIPANTS} seats. A row here means
 * "this user may bid on this listing right now". Anyone can still watch an auction without a
 * row; watching is a WebSocket connection, not a seat.
 *
 * <p>{@code last_active_at} is refreshed by the browser heartbeat. Someone who closes their
 * laptop stops sending heartbeats, and ParticipantSweeper frees their seat so the next person
 * in the queue gets in. That is why the table stores a heartbeat at all: without it a crashed
 * browser would hold a seat until the auction ended.
 *
 * <p>This DAO has no model class because a participant row has no behaviour: callers want ids
 * and counts, not objects. {@code mapRow} returns the user id so the inherited helpers still
 * work.
 */
public class AuctionParticipantDAO extends BaseDAO<Integer> {

    public AuctionParticipantDAO() {
        // No auto-increment key: the primary key is (listing_id, user_id). Nothing here calls
        // insert(), which is the only helper that needs an id column.
        super("AuctionParticipants", "user_id");
    }

    @Override
    protected Integer mapRow(ResultSet rs) throws SQLException {
        return rs.getInt("user_id");
    }

    /** How many seats are taken. Call inside the transaction that holds the listing lock. */
    public long count(Connection conn, int listingId) throws SQLException {
        return queryLong(conn,
            "SELECT COUNT(*) FROM AuctionParticipants WHERE listing_id = ?", listingId);
    }

    /** Whether this user holds a seat. Checked before every bid. */
    public boolean isParticipant(Connection conn, int listingId, int userId) throws SQLException {
        return queryLong(conn,
            "SELECT COUNT(*) FROM AuctionParticipants WHERE listing_id = ? AND user_id = ?",
            listingId, userId) > 0;
    }

    /** Everyone holding a seat, for notifying the room when the auction ends. */
    public List<Integer> findUserIds(Connection conn, int listingId) throws SQLException {
        return queryList(conn,
            "SELECT user_id FROM AuctionParticipants WHERE listing_id = ?", listingId);
    }

    /**
     * Gives this user a seat. Does nothing if they already have one, so a browser that
     * reconnects after a dropped WebSocket does not fail on the primary key.
     *
     * @return 1 if a seat was taken, 0 if they already had one
     */
    public int add(Connection conn, int listingId, int userId, Instant now) throws SQLException {
        if (isParticipant(conn, listingId, userId)) {
            return 0;
        }
        return update(conn,
            "INSERT INTO AuctionParticipants (listing_id, user_id, joined_at, last_active_at) "
            + "VALUES (?, ?, ?, ?)",
            listingId, userId, now, now);
    }

    /** Frees this user's seat. Returns 0 if they did not have one. */
    public int remove(Connection conn, int listingId, int userId) throws SQLException {
        return update(conn,
            "DELETE FROM AuctionParticipants WHERE listing_id = ? AND user_id = ?",
            listingId, userId);
    }

    public int removeIfIdle(Connection conn, int listingId, int userId, Instant cutoff)
            throws SQLException {
        return update(conn, "DELETE FROM AuctionParticipants WHERE listing_id = ? AND user_id = ? "
            + "AND last_active_at < ?", listingId, userId, cutoff);
    }

    /** Frees every seat in an auction. Called when the auction closes. */
    public int removeAll(Connection conn, int listingId) throws SQLException {
        return update(conn, "DELETE FROM AuctionParticipants WHERE listing_id = ?", listingId);
    }

    /** Records a heartbeat, so the sweeper leaves this seat alone. */
    public int touch(int listingId, int userId, Instant now) throws SQLException {
        return update(
            "UPDATE AuctionParticipants SET last_active_at = ? "
            + "WHERE listing_id = ? AND user_id = ?",
            now, listingId, userId);
    }

    public int touch(Connection conn, int listingId, int userId, Instant now) throws SQLException {
        return update(conn, "UPDATE AuctionParticipants SET last_active_at = ? "
            + "WHERE listing_id = ? AND user_id = ?", now, listingId, userId);
    }

    /**
     * Seats whose last heartbeat is older than {@code cutoff}, as listing/user pairs. The
     * sweeper frees each one and admits whoever is next in that auction's queue.
     */
    public List<int[]> findIdle(Instant cutoff, int limit) throws SQLException {
        try (Connection conn = getConnection()) {
            return query(conn,
                "SELECT listing_id, user_id FROM AuctionParticipants WHERE last_active_at < ? "
                + "ORDER BY last_active_at LIMIT " + Math.max(1, limit),
                rs -> new int[] { rs.getInt(1), rs.getInt(2) }, cutoff);
        }
    }
}
