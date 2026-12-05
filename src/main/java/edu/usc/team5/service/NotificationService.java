package edu.usc.team5.service;

import edu.usc.team5.dao.NotificationDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.User;
import edu.usc.team5.realtime.NotificationSocket;
import edu.usc.team5.util.Json;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Saves notifications and delivers them, as the Detailed Design describes: save it in the
 * database, then if the user is online push it to their bell over the WebSocket, and if they
 * are offline email them.
 *
 * There are two ways in.
 *
 * <p><b>From the auction code</b>, through the {@link AuctionNotifier} methods (outbid, won,
 * sold, ...). Those run inside the bid's or the sale's transaction, so the row is saved with
 * the caller's connection and only becomes real when that transaction commits. Delivery
 * therefore waits: a background thread checks that the row was really committed before it
 * pushes or emails. A bid that rolls back never reaches anyone.
 *
 * <p><b>From anywhere else</b>, through {@link #send}, for things that are not part of a
 * transaction:
 *
 * <pre>
 * NotificationService.getInstance().trySend(sellerId, NotificationType.LISTING_REMOVED, listingId,
 *         "An admin removed your listing for USC vs UCLA.");
 * </pre>
 *
 * <p><b>Threads.</b> Delivery runs on one background thread, so a slow email server can never
 * hold up the thread that is placing a bid or closing an auction.
 */
public class NotificationService implements AuctionNotifier {

    /** Matches Notifications.message VARCHAR(255). */
    public static final int MAX_MESSAGE_LENGTH = 255;

    /** How many times, and how far apart, delivery checks whether the transaction committed. */
    private static final int COMMIT_CHECKS = 5;
    private static final long COMMIT_CHECK_MILLIS = 400;

    /** Sends text to a user's open browser tabs. Returns true if the user is online. */
    @FunctionalInterface
    public interface Pusher {
        boolean push(int userId, String json);
    }

    private static final NotificationService INSTANCE = new NotificationService(
        new NotificationDAO(), new UserDAO(), new EmailService(), NotificationSocket::pushToUser,
        Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "notification-delivery");
            thread.setDaemon(true); // never keeps Tomcat from shutting down
            return thread;
        }),
        COMMIT_CHECK_MILLIS);

    private final NotificationDAO dao;
    private final UserDAO users;
    private final EmailService email;
    private final Pusher pusher;
    private final Executor deliveryThread;
    private final long commitCheckMillis;

    public static NotificationService getInstance() {
        return INSTANCE;
    }

    /**
     * Tests pass in fakes, plus an executor that runs the delivery right away
     * ({@code Runnable::run}) and a wait of 0. Everything else uses {@link #getInstance()}.
     */
    public NotificationService(NotificationDAO dao, UserDAO users, EmailService email, Pusher pusher,
                               Executor deliveryThread, long commitCheckMillis) {
        this.dao = dao;
        this.users = users;
        this.email = email;
        this.pusher = pusher;
        this.deliveryThread = deliveryThread;
        this.commitCheckMillis = commitCheckMillis;
    }

    // ---------------------------------------------------------------- sending

    /**
     * Saves a notification and delivers it (bell if online, email if not).
     *
     * @param listingId the listing it is about, or null
     * @return the saved notification
     * @throws SQLException if it could not be saved (nothing is delivered in that case)
     */
    public Notification send(int userId, NotificationType type, Integer listingId, String message)
            throws SQLException {
        Notification saved = dao.create(userId, type, listingId, clean(type, message));
        deliveryThread.execute(() -> deliver(saved));
        return saved;
    }

    /**
     * Same as {@link #send}, but never throws. Use it where a notification problem must not
     * undo the real work. Returns null if it could not be saved.
     */
    public Notification trySend(int userId, NotificationType type, Integer listingId, String message) {
        try {
            return send(userId, type, listingId, message);
        } catch (SQLException | RuntimeException e) {
            System.err.println("Could not save " + type + " notification for user " + userId + ": " + e);
            return null;
        }
    }

    /** Saves inside the caller's transaction and delivers once that transaction has committed. */
    private void sendInTransaction(Connection conn, int userId, NotificationType type, int listingId,
                                   String message) throws SQLException {
        Notification saved = dao.create(conn, userId, type, listingId, clean(type, message));
        deliveryThread.execute(() -> deliverOnceCommitted(saved));
    }

    private static String clean(NotificationType type, String message) {
        if (type == null) {
            throw new IllegalArgumentException("type is required");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message is required");
        }
        String text = message.trim();
        if (text.length() > MAX_MESSAGE_LENGTH) {
            text = text.substring(0, MAX_MESSAGE_LENGTH - 3) + "...";
        }
        return text;
    }

    // ---------------------------------------------------------------- delivery (background thread)

    /**
     * Waits for the transaction that saved this notification to commit. A row saved inside a
     * transaction is invisible to every other connection until the commit, so looking it up
     * on a fresh connection answers "did it commit yet". If it never shows up, the transaction
     * rolled back and there is nothing to deliver.
     */
    private void deliverOnceCommitted(Notification saved) {
        try {
            for (int check = 0; check < COMMIT_CHECKS; check++) {
                Thread.sleep(commitCheckMillis);
                if (dao.findById(saved.notificationId()).isPresent()) {
                    deliver(saved);
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the server is shutting down
        } catch (SQLException | RuntimeException e) {
            System.err.println("Could not deliver notification " + saved.notificationId() + ": " + e);
        }
    }

    /** Bell if the user has a tab open, otherwise email. The notification is already saved. */
    private void deliver(Notification saved) {
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("event", "notification");
            event.put("notification", saved);
            event.put("unreadCount", dao.countUnread(saved.userId()));
            boolean online = pusher.push(saved.userId(), Json.toJson(event));
            if (!online) {
                Optional<User> user = users.findById(saved.userId());
                if (user.isPresent()) {
                    email.send(user.get().email(), "Trojan Ticket Exchange: you have a new notification",
                        saved.message());
                }
            }
        } catch (Exception e) {
            // Delivery is best effort: the user still sees it in the bell on their next page load
            System.err.println("Could not deliver notification " + saved.notificationId() + ": " + e);
        }
    }

    // ---------------------------------------------------------------- reading (the bell)

    public List<Notification> getUnread(int userId) throws SQLException {
        return dao.findUnread(userId);
    }

    public List<Notification> getRecent(int userId, int limit) throws SQLException {
        return dao.findRecent(userId, limit);
    }

    public int countUnread(int userId) throws SQLException {
        return dao.countUnread(userId);
    }

    /** Returns false if the notification does not exist or is not this user's. */
    public boolean markRead(long notificationId, int userId) throws SQLException {
        return dao.markRead(notificationId, userId);
    }

    public int markAllRead(int userId) throws SQLException {
        return dao.markAllRead(userId);
    }

    // ---------------------------------------------------------------- listing removed by an admin

    /**
     * Tells a seller or participant that an admin removed a listing. Runs inside the removal's
     * transaction, like the auction notices below, so nobody is told about a removal that
     * then rolled back.
     */
    public void listingRemoved(Connection conn, int userId, int listingId, boolean isSeller)
            throws SQLException {
        String message;
        if (isSeller) {
            message = "An admin removed your listing. The tickets are back in your account.";
        } else {
            message = "An admin removed an auction you joined. No funds were taken.";
        }
        sendInTransaction(conn, userId, NotificationType.LISTING_REMOVED, listingId, message);
    }

    // ---------------------------------------------------------------- AuctionNotifier
    // Same wording and types as DbAuctionNotifier, which this replaces. The difference is that
    // these rows also record the listing and get delivered to the bell or by email.

    @Override
    public void outbid(Connection conn, int userId, int listingId, BigDecimal newPrice) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.OUTBID, listingId,
            "You were outbid. The leading bid is now " + money(newPrice) + ".");
    }

    @Override
    public void won(Connection conn, int userId, int listingId, BigDecimal amount) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.WON, listingId,
            "You won the auction for " + money(amount) + ". The tickets are now yours.");
    }

    @Override
    public void sold(Connection conn, int sellerId, int listingId, BigDecimal amount) throws SQLException {
        sendInTransaction(conn, sellerId, NotificationType.SOLD, listingId,
            "Your listing sold for " + money(amount) + ". Your balance has been credited.");
    }

    @Override
    public void expired(Connection conn, int sellerId, int listingId) throws SQLException {
        sendInTransaction(conn, sellerId, NotificationType.EXPIRED, listingId,
            "Your listing ended without a sale. The tickets are back in your account.");
    }

    @Override
    public void paymentFailed(Connection conn, int userId, int listingId, BigDecimal amount)
            throws SQLException {
        sendInTransaction(conn, userId, NotificationType.EXPIRED, listingId,
            "An auction you were leading at " + money(amount)
            + " could not be completed because your balance did not cover it.");
    }

    @Override
    public void duplicateTicket(Connection conn, int userId, int listingId) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.EXPIRED, listingId,
            "Your purchase could not complete because you already have a ticket for this game.");
    }

    @Override
    public void bundleExpired(Connection conn, int userId, int listingId) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.EXPIRED, listingId,
            "An auction you bid on ended without a sale because the listing contained multiple tickets.");
    }

    @Override
    public void lostAuction(Connection conn, int userId, int listingId) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.OUTBID, listingId,
            "An auction you bid on has ended. Someone else won it.");
    }

    @Override
    public void queueAdmitted(Connection conn, int userId, int listingId) throws SQLException {
        sendInTransaction(conn, userId, NotificationType.QUEUE_ADMITTED, listingId,
            "A spot opened up in an auction you were waiting for. You can bid now.");
    }

    /** "55.5" becomes "$55.50", so every notification shows money the same way. */
    private static String money(BigDecimal amount) {
        return amount == null ? "$0.00" : "$" + amount.setScale(2, RoundingMode.HALF_UP);
    }
}
