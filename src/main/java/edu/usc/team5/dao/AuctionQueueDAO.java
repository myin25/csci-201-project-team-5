package edu.usc.team5.dao;

import edu.usc.team5.model.AuctionQueueEntry;
import edu.usc.team5.model.QueueStatus;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the AuctionQueue table: the line of users waiting for a seat in a full auction.
 *
 * {@code position} is handed out once, in join order, and never shifts. When a seat frees up
 * the lowest-positioned WAITING row is flipped to ADMITTED and a seat is created for that user.
 * Leaving marks the row LEFT instead of deleting it, so positions behind it stay stable.
 *
 * <p>Every write here runs inside the transaction that holds the Listings row lock (see
 * {@link ListingDAO#findForUpdate}). That is what stops two people from being handed the same
 * position, and what stops the 101st and 102nd arrivals from both being admitted to the last
 * free seat.
 */
public class AuctionQueueDAO extends BaseDAO<AuctionQueueEntry> {

    public AuctionQueueDAO() {
        super("AuctionQueue", "queue_id");
    }

    @Override
    protected AuctionQueueEntry mapRow(ResultSet rs) throws SQLException {
        return new AuctionQueueEntry(
            rs.getInt("queue_id"),
            rs.getInt("listing_id"),
            rs.getInt("user_id"),
            rs.getInt("position"),
            getInstant(rs, "joined_at"),
            getEnum(rs, "status", QueueStatus.class));
    }

    /** This user's queue row for this auction, whatever its status, or empty if never queued. */
    public Optional<AuctionQueueEntry> find(Connection conn, int listingId, int userId)
            throws SQLException {
        return queryOne(conn,
            "SELECT * FROM AuctionQueue WHERE listing_id = ? AND user_id = ?", listingId, userId);
    }

    /** The next person in line, or empty when nobody is waiting. */
    public Optional<AuctionQueueEntry> findNextWaiting(Connection conn, int listingId)
            throws SQLException {
        return queryOne(conn,
            "SELECT * FROM AuctionQueue WHERE listing_id = ? AND status = 'WAITING' "
            + "ORDER BY position LIMIT 1", listingId);
    }

    /** How many are still waiting, so the page can say "you are 3rd of 12". */
    public long countWaiting(Connection conn, int listingId) throws SQLException {
        return queryLong(conn,
            "SELECT COUNT(*) FROM AuctionQueue WHERE listing_id = ? AND status = 'WAITING'",
            listingId);
    }

    public List<Integer> findWaitingUserIds(Connection conn, int listingId) throws SQLException {
        return query(conn, "SELECT user_id FROM AuctionQueue WHERE listing_id = ? AND status = 'WAITING'",
            rs -> rs.getInt("user_id"), listingId);
    }

    /**
     * How many places are ahead of this user in the line, counting only people still waiting.
     * Returns 1 for the person at the front.
     */
    public long placeInLine(Connection conn, int listingId, int position) throws SQLException {
        return queryLong(conn,
            "SELECT COUNT(*) + 1 FROM AuctionQueue WHERE listing_id = ? AND status = 'WAITING' "
            + "AND position < ?", listingId, position);
    }

    /**
     * Puts a user at the back of the line and returns the row.
     *
     * A user who queued before and left keeps their original position, because re-queuing would
     * otherwise let someone jump the line by leaving and rejoining.
     */
    public AuctionQueueEntry enqueue(Connection conn, int listingId, int userId, Instant now)
            throws SQLException {
        Optional<AuctionQueueEntry> existing = find(conn, listingId, userId);
        if (existing.isPresent()) {
            AuctionQueueEntry entry = existing.get();
            update(conn, "UPDATE AuctionQueue SET status = 'WAITING', last_active_at = ? "
                + "WHERE listing_id = ? AND user_id = ?", now, listingId, userId);
            if (!entry.isWaiting()) {
                return new AuctionQueueEntry(entry.queueId(), listingId, userId, entry.position(),
                    entry.joinedAt(), QueueStatus.WAITING);
            }
            return entry;
        }
        int position = (int) (queryLong(conn,
            "SELECT COALESCE(MAX(position), 0) + 1 FROM AuctionQueue WHERE listing_id = ?",
            listingId));
        long queueId = insert(conn,
            "INSERT INTO AuctionQueue (listing_id, user_id, position, joined_at, last_active_at, status) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
            listingId, userId, position, now, now, QueueStatus.WAITING);
        return new AuctionQueueEntry((int) queueId, listingId, userId, position, now,
            QueueStatus.WAITING);
    }

    /** Moves one queue row to a new status. Returns 0 if the user was never in this queue. */
    public int setStatus(Connection conn, int listingId, int userId, QueueStatus status)
            throws SQLException {
        return update(conn,
            "UPDATE AuctionQueue SET status = ? WHERE listing_id = ? AND user_id = ?",
            status, listingId, userId);
    }

    /** Empties the queue when an auction closes: everyone still waiting is marked LEFT. */
    public int clearWaiting(Connection conn, int listingId) throws SQLException {
        return update(conn,
            "UPDATE AuctionQueue SET status = 'LEFT' WHERE listing_id = ? AND status = 'WAITING'",
            listingId);
    }

    public int touchWaiting(int listingId, int userId, Instant now) throws SQLException {
        return update("UPDATE AuctionQueue SET last_active_at = ? "
            + "WHERE listing_id = ? AND user_id = ? AND status = 'WAITING'", now, listingId, userId);
    }

    public int expireWaiting(Connection conn, int listingId, Instant cutoff) throws SQLException {
        return update(conn, "UPDATE AuctionQueue SET status = 'LEFT' "
            + "WHERE listing_id = ? AND status = 'WAITING' AND last_active_at < ?", listingId, cutoff);
    }

    public List<Integer> findListingsWithIdleWaiters(Instant cutoff, int limit)
            throws SQLException {
        try (Connection conn = getConnection()) {
            return query(conn, "SELECT DISTINCT listing_id FROM AuctionQueue "
                + "WHERE status = 'WAITING' AND last_active_at < ? ORDER BY listing_id LIMIT "
                + Math.max(1, limit), rs -> rs.getInt("listing_id"), cutoff);
        }
    }
}
