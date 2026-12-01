package edu.usc.team5.dao;

import edu.usc.team5.model.NotificationType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;

/**
 * Inserts rows into the Notifications table.
 *
 * Write-only on purpose. The dashboard team owns reading notifications, marking them read and
 * the unread-count bell; the auction lifecycle only needs to raise them. Splitting the write
 * side out means neither half has to wait for the other, and the two can be folded into one
 * NotificationDAO later without touching any caller: the auction code talks to
 * {@link edu.usc.team5.service.AuctionNotifier}, not to this class.
 */
public class NotificationWriteDAO extends BaseDAO<Long> {

    public NotificationWriteDAO() {
        super("Notifications", "notification_id");
    }

    @Override
    protected Long mapRow(ResultSet rs) throws SQLException {
        return rs.getLong("notification_id");
    }

    /**
     * Saves one notification as unread.
     *
     * {@code message} is truncated to the 255 characters the column holds, because a message
     * too long for the column would otherwise abort the transaction that is settling an
     * auction. A clipped sentence is a better outcome than a sale that rolls back.
     */
    public long create(Connection conn, int userId, NotificationType type, String message,
                       Instant now) throws SQLException {
        String text = message == null ? "" : message;
        if (text.length() > 255) {
            text = text.substring(0, 255);
        }
        return insert(conn,
            "INSERT INTO Notifications (user_id, message, type, is_read, created_at) "
            + "VALUES (?, ?, ?, ?, ?)",
            userId, text, type, false, now);
    }
}
