package edu.usc.team5.service;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.testing.Fakes.FakeEmailService;
import edu.usc.team5.testing.Fakes.FakeNotificationDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationServiceTest {

    /** Stands in for the WebSocket: remembers what was pushed and to whom. */
    private static class FakePusher implements NotificationService.Pusher {
        final List<Integer> users = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        boolean online = true;
        boolean broken;

        @Override
        public boolean push(int userId, String json) {
            if (broken) {
                throw new IllegalStateException("socket closed");
            }
            if (online) {
                users.add(userId);
                messages.add(json);
            }
            return online;
        }
    }

    private FakeNotificationDAO dao;
    private FakeUserDAO users;
    private FakeEmailService email;
    private FakePusher pusher;
    private NotificationService service;
    private int tommy;
    private int dmitrii;

    @BeforeEach
    void setUp() {
        Clock.setFixed(Instant.parse("2026-11-28T12:00:00Z"));
        dao = new FakeNotificationDAO();
        users = new FakeUserDAO();
        email = new FakeEmailService();
        pusher = new FakePusher();
        // Runnable::run delivers on the calling thread, with no waiting, so tests are instant
        service = new NotificationService(dao, users, email, pusher, Runnable::run, 0);
        tommy = users.add("tommy", "Password1", "0.00");
        dmitrii = users.add("dmitrii", "Password1", "0.00");
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    // ---------- send ----------

    @Test
    void sendSavesAnUnreadNotification() throws Exception {
        Notification saved = service.send(tommy, NotificationType.OUTBID, 7, "You were outbid.");
        assertTrue(saved.notificationId() > 0);

        List<Notification> unread = service.getUnread(tommy);
        assertEquals(1, unread.size());
        assertEquals(NotificationType.OUTBID, unread.get(0).type());
        assertEquals("You were outbid.", unread.get(0).message());
        assertEquals(Integer.valueOf(7), unread.get(0).listingId());
        assertFalse(unread.get(0).read());
        assertEquals(1, service.countUnread(tommy));
    }

    @Test
    void anOnlineUserGetsAPushWithTheNewUnreadCountAndNoEmail() throws Exception {
        service.send(tommy, NotificationType.WON, null, "You won!");
        service.send(tommy, NotificationType.SOLD, 9, "Your ticket sold.");

        assertEquals(List.of(tommy, tommy), pusher.users);
        JsonObject event = JsonParser.parseString(pusher.messages.get(1)).getAsJsonObject();
        assertEquals("notification", event.get("event").getAsString());
        assertEquals(2, event.get("unreadCount").getAsInt());
        JsonObject pushed = event.getAsJsonObject("notification");
        assertEquals(2, pushed.get("notificationId").getAsInt());
        assertEquals("SOLD", pushed.get("type").getAsString());
        assertEquals("Your ticket sold.", pushed.get("message").getAsString());
        assertEquals(9, pushed.get("listingId").getAsInt());
        assertEquals("2026-11-28T12:00:00Z", pushed.get("createdAt").getAsString());
        assertFalse(pushed.get("read").getAsBoolean());
        assertTrue(email.recipients.isEmpty());
    }

    @Test
    void anOfflineUserIsEmailedAndItIsSavedForLater() throws Exception {
        pusher.online = false;
        service.send(tommy, NotificationType.AUCTION_STARTED, null, "Your auction started.");
        assertTrue(pusher.messages.isEmpty());
        assertEquals(List.of("tommy@usc.edu"), email.recipients);
        assertEquals("Your auction started.", email.bodies.get(0));
        assertEquals(1, service.countUnread(tommy));
    }

    @Test
    void aBrokenSocketOrEmailServerDoesNotLoseTheNotificationOrThrow() throws Exception {
        pusher.broken = true;
        assertNotNull(service.send(tommy, NotificationType.OUTBID, null, "You were outbid."));
        pusher.broken = false;
        pusher.online = false;
        email.failing = true;
        assertNotNull(service.send(tommy, NotificationType.OUTBID, null, "Outbid again."));
        assertEquals(2, service.countUnread(tommy));
    }

    @Test
    void nothingIsDeliveredIfSavingFails() {
        dao.failing = true;
        assertThrows(SQLException.class, () -> service.send(tommy, NotificationType.OUTBID, null, "x"));
        assertTrue(pusher.messages.isEmpty());
        assertTrue(email.recipients.isEmpty());
    }

    @Test
    void trySendReturnsNullInsteadOfThrowing() {
        dao.failing = true;
        assertNull(service.trySend(tommy, NotificationType.OUTBID, null, "lost"));
        assertNull(service.trySend(tommy, null, null, "no type"));
        dao.failing = false;
        assertNotNull(service.trySend(tommy, NotificationType.OUTBID, null, "ok"));
    }

    @Test
    void aTooLongMessageIsShortenedToFitTheColumn() throws Exception {
        Notification saved = service.send(tommy, NotificationType.OUTBID, null, "x".repeat(400));
        assertEquals(255, saved.message().length());
        assertTrue(saved.message().endsWith("..."));
        assertEquals(255, service.send(tommy, NotificationType.OUTBID, null, "y".repeat(255)).message().length());
    }

    @Test
    void blankMessageOrMissingTypeIsAProgrammingError() {
        assertThrows(IllegalArgumentException.class, () -> service.send(tommy, NotificationType.OUTBID, null, " "));
        assertThrows(IllegalArgumentException.class, () -> service.send(tommy, NotificationType.OUTBID, null, null));
        assertThrows(IllegalArgumentException.class, () -> service.send(tommy, null, null, "hello"));
    }

    // ---------- the auction code's way in (AuctionNotifier) ----------

    @Test
    void outbidFromTheAuctionCodeIsSavedWithItsListingAndPushed() throws Exception {
        service.outbid(null, tommy, 42, new BigDecimal("85.5"));

        Notification saved = service.getUnread(tommy).get(0);
        assertEquals(NotificationType.OUTBID, saved.type());
        assertEquals(Integer.valueOf(42), saved.listingId());
        assertEquals("You were outbid. The leading bid is now $85.50.", saved.message());
        assertEquals(List.of(tommy), pusher.users);
    }

    @Test
    void everyAuctionEventReachesTheRightUserWithTheRightType() throws Exception {
        service.won(null, tommy, 1, new BigDecimal("60"));
        service.sold(null, dmitrii, 1, new BigDecimal("60"));
        service.expired(null, dmitrii, 2);
        service.paymentFailed(null, tommy, 3, new BigDecimal("70"));
        service.lostAuction(null, tommy, 4);
        service.queueAdmitted(null, tommy, 5);

        List<Notification> forTommy = service.getRecent(tommy, 50);
        assertEquals(4, forTommy.size());
        assertEquals(NotificationType.QUEUE_ADMITTED, forTommy.get(0).type());
        assertEquals(NotificationType.OUTBID, forTommy.get(1).type());   // lost the auction
        assertEquals(NotificationType.EXPIRED, forTommy.get(2).type());  // payment failed
        assertEquals(NotificationType.WON, forTommy.get(3).type());
        assertTrue(forTommy.get(3).message().contains("$60.00"));

        List<Notification> forDmitrii = service.getRecent(dmitrii, 50);
        assertEquals(NotificationType.EXPIRED, forDmitrii.get(0).type());
        assertEquals(NotificationType.SOLD, forDmitrii.get(1).type());
        assertEquals(6, pusher.users.size());
    }

    @Test
    void aBidThatRollsBackIsNeverPushedOrEmailed() throws Exception {
        // White box: delivery looks the row up on a fresh connection first. A row from a
        // transaction that rolled back is not there, so nobody is told about it.
        dao.rollingBack = true;
        service.outbid(null, tommy, 42, new BigDecimal("85.50"));
        pusher.online = false;
        service.won(null, tommy, 42, new BigDecimal("85.50"));

        assertTrue(pusher.messages.isEmpty());
        assertTrue(email.recipients.isEmpty());
        assertEquals(0, service.countUnread(tommy));
    }

    // ---------- reading and marking read ----------

    @Test
    void newestComesFirst() throws Exception {
        service.send(tommy, NotificationType.OUTBID, null, "first");
        service.send(tommy, NotificationType.OUTBID, null, "second");
        assertEquals("second", service.getUnread(tommy).get(0).message());
    }

    @Test
    void usersOnlySeeTheirOwnNotifications() throws Exception {
        service.send(tommy, NotificationType.OUTBID, null, "for tommy");
        assertTrue(service.getUnread(dmitrii).isEmpty());
        assertEquals(0, service.countUnread(dmitrii));
    }

    @Test
    void markReadChangesOnlyThatNotification() throws Exception {
        Notification a = service.send(tommy, NotificationType.OUTBID, null, "a");
        service.send(tommy, NotificationType.OUTBID, null, "b");

        assertTrue(service.markRead(a.notificationId(), tommy));
        assertEquals(1, service.countUnread(tommy));
        assertEquals("b", service.getUnread(tommy).get(0).message());

        List<Notification> recent = service.getRecent(tommy, 50);
        assertEquals(2, recent.size());
        assertFalse(recent.get(0).read());
        assertTrue(recent.get(1).read());
    }

    @Test
    void aUserCannotMarkSomeoneElsesNotificationRead() throws Exception {
        Notification mine = service.send(tommy, NotificationType.OUTBID, null, "for tommy");
        assertFalse(service.markRead(mine.notificationId(), dmitrii));
        assertEquals(1, service.countUnread(tommy));
        assertFalse(service.markRead(9999, tommy)); // no such notification
    }

    @Test
    void markAllReadOnlyTouchesThatUser() throws Exception {
        service.send(tommy, NotificationType.OUTBID, null, "a");
        service.send(tommy, NotificationType.WON, null, "b");
        service.send(dmitrii, NotificationType.SOLD, null, "c");

        assertEquals(2, service.markAllRead(tommy));
        assertEquals(0, service.countUnread(tommy));
        assertEquals(1, service.countUnread(dmitrii));
    }
}
