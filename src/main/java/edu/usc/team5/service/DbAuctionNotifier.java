package edu.usc.team5.service;

import edu.usc.team5.dao.NotificationWriteDAO;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.util.Clock;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Writes auction notifications straight into the Notifications table.
 *
 * This is the stand-in until the dashboard team's NotificationService exists. It saves the row,
 * which is all the auction lifecycle needs to be correct; pushing a saved notification to a
 * logged-in user's bell and emailing people who are offline is their half, and they get it by
 * implementing {@link AuctionNotifier} and handing their version to the services.
 *
 * <p>The money in each message is formatted once here, so "$55.50" reads the same in every
 * notification regardless of which service raised it.
 *
 * <p>One known gap: the Notifications.type column has no PAYMENT_FAILED value, so a sale that
 * fell through is recorded as EXPIRED with a message that explains what happened. Worth adding
 * to the enum in a schema change rather than working around further.
 */
public class DbAuctionNotifier implements AuctionNotifier {

    private final NotificationWriteDAO notifications;

    public DbAuctionNotifier() {
        this(new NotificationWriteDAO());
    }

    public DbAuctionNotifier(NotificationWriteDAO notifications) {
        this.notifications = notifications;
    }

    @Override
    public void outbid(Connection conn, int userId, int listingId, BigDecimal newPrice)
            throws SQLException {
        save(conn, userId, NotificationType.OUTBID,
            "You were outbid. The leading bid is now " + money(newPrice) + ".");
    }

    @Override
    public void won(Connection conn, int userId, int listingId, BigDecimal amount)
            throws SQLException {
        save(conn, userId, NotificationType.WON,
            "You won the auction for " + money(amount) + ". The tickets are now yours.");
    }

    @Override
    public void sold(Connection conn, int sellerId, int listingId, BigDecimal amount)
            throws SQLException {
        save(conn, sellerId, NotificationType.SOLD,
            "Your listing sold for " + money(amount) + ". Your balance has been credited.");
    }

    @Override
    public void expired(Connection conn, int sellerId, int listingId) throws SQLException {
        save(conn, sellerId, NotificationType.EXPIRED,
            "Your listing ended without a sale. The tickets are back in your account.");
    }

    @Override
    public void paymentFailed(Connection conn, int userId, int listingId, BigDecimal amount)
            throws SQLException {
        save(conn, userId, NotificationType.EXPIRED,
            "An auction you were leading at " + money(amount)
            + " could not be completed because your balance did not cover it.");
    }

    @Override
    public void duplicateTicket(Connection conn, int userId, int listingId) throws SQLException {
        save(conn, userId, NotificationType.EXPIRED,
            "Your purchase could not complete because you already have a ticket for this game.");
    }

    @Override
    public void bundleExpired(Connection conn, int userId, int listingId) throws SQLException {
        save(conn, userId, NotificationType.EXPIRED,
            "An auction you bid on ended without a sale because the listing contained multiple tickets.");
    }

    @Override
    public void lostAuction(Connection conn, int userId, int listingId) throws SQLException {
        save(conn, userId, NotificationType.OUTBID,
            "An auction you bid on has ended. Someone else won it.");
    }

    @Override
    public void queueAdmitted(Connection conn, int userId, int listingId) throws SQLException {
        save(conn, userId, NotificationType.QUEUE_ADMITTED,
            "A spot opened up in an auction you were waiting for. You can bid now.");
    }

    private void save(Connection conn, int userId, NotificationType type, String message)
            throws SQLException {
        notifications.create(conn, userId, type, message, Clock.now());
    }

    /** "55.5" becomes "$55.50", so every notification shows money the same way. */
    private static String money(BigDecimal amount) {
        return amount == null ? "$0.00" : "$" + amount.setScale(2, java.math.RoundingMode.HALF_UP);
    }
}
