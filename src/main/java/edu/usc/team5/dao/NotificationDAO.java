package edu.usc.team5.dao;

import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.util.Clock;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

/** SQL for the Notifications table. */
public class NotificationDAO extends BaseDAO<Notification> {

    private static final String NEWEST_FIRST = " ORDER BY created_at DESC, notification_id DESC";

    public NotificationDAO() {
        super("Notifications", "notification_id");
    }

    @Override
    protected Notification mapRow(ResultSet rs) throws SQLException {
        return new Notification(
            rs.getLong("notification_id"),
            rs.getInt("user_id"),
            getNullableInt(rs, "listing_id"),
            getEnum(rs, "type", NotificationType.class),
            rs.getString("message"),
            rs.getBoolean("is_read"),
            getInstant(rs, "created_at"));
    }

    /** Saves a new unread notification and returns it with its id. */
    public Notification create(int userId, NotificationType type, Integer listingId, String message)
            throws SQLException {
        try (Connection conn = getConnection()) {
            return create(conn, userId, type, listingId, message);
        }
    }

    public Notification create(Connection conn, int userId, NotificationType type, Integer listingId,
                               String message) throws SQLException {
        Instant now = Clock.now();
        long id = insert(conn,
            "INSERT INTO Notifications (user_id, listing_id, type, message, is_read, created_at) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
            userId, listingId, type, message, false, now);
        return new Notification(id, userId, listingId, type, message, false, now);
    }

    /** Unread notifications, newest first. */
    public List<Notification> findUnread(int userId) throws SQLException {
        return queryList("SELECT * FROM Notifications WHERE user_id = ? AND is_read = ?" + NEWEST_FIRST,
            userId, false);
    }

    public List<Notification> findUnread(Connection conn, int userId) throws SQLException {
        return queryList(conn, "SELECT * FROM Notifications WHERE user_id = ? AND is_read = ?" + NEWEST_FIRST,
            userId, false);
    }

    /** Read and unread notifications, newest first, at most {@code limit} of them. */
    public List<Notification> findRecent(int userId, int limit) throws SQLException {
        try (Connection conn = getConnection()) {
            return findRecent(conn, userId, limit);
        }
    }

    public List<Notification> findRecent(Connection conn, int userId, int limit) throws SQLException {
        return queryList(conn, "SELECT * FROM Notifications WHERE user_id = ?" + NEWEST_FIRST + " LIMIT ?",
            userId, limit);
    }

    public int countUnread(int userId) throws SQLException {
        return (int) queryLong("SELECT COUNT(*) FROM Notifications WHERE user_id = ? AND is_read = ?",
            userId, false);
    }

    public int countUnread(Connection conn, int userId) throws SQLException {
        return (int) queryLong(conn, "SELECT COUNT(*) FROM Notifications WHERE user_id = ? AND is_read = ?",
            userId, false);
    }

    /**
     * Marks one notification read. The user_id check means a user can only mark their own.
     * Returns false if the notification does not exist or belongs to someone else.
     */
    public boolean markRead(long notificationId, int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return markRead(conn, notificationId, userId);
        }
    }

    public boolean markRead(Connection conn, long notificationId, int userId) throws SQLException {
        return update(conn, "UPDATE Notifications SET is_read = ? WHERE notification_id = ? AND user_id = ?",
            true, notificationId, userId) == 1;
    }

    /** Marks all of a user's notifications read. Returns how many changed. */
    public int markAllRead(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return markAllRead(conn, userId);
        }
    }

    public int markAllRead(Connection conn, int userId) throws SQLException {
        return update(conn, "UPDATE Notifications SET is_read = ? WHERE user_id = ? AND is_read = ?",
            true, userId, false);
    }
}
