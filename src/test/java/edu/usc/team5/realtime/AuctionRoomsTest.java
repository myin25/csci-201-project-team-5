package edu.usc.team5.realtime;

import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The in-memory rooms that make a bid show up on everyone's screen at once.
 *
 * The WebSocket sessions are mocks, so this runs without Tomcat. The interesting cases are the
 * ones that only happen in a real auction: a browser that died without closing its socket
 * (which must not stop the others from being told about a new bid), and a room that has to be
 * emptied when the auction ends.
 */
class AuctionRoomsTest {

    private static final int LISTING = 42;

    private AuctionRooms rooms;

    @BeforeEach
    void setUp() {
        rooms = AuctionRooms.get();
        rooms.clear();
    }

    @AfterEach
    void tearDown() {
        // The registry is a singleton shared by every test in the JVM, so each test leaves it
        // as it found it.
        rooms.clear();
    }

    /** A connected browser. {@code userId} is the logged-in user, or null for a guest. */
    private static Session openSession(Integer userId) throws IOException {
        Session session = mock(Session.class);
        RemoteEndpoint.Basic remote = mock(RemoteEndpoint.Basic.class);
        Map<String, Object> properties = new HashMap<>();
        if (userId != null) {
            properties.put(AuctionRooms.USER_ID, userId);
        }
        when(session.isOpen()).thenReturn(true);
        when(session.getUserProperties()).thenReturn(properties);
        when(session.getBasicRemote()).thenReturn(remote);
        return session;
    }

    @Test
    @DisplayName("a new bid reaches every browser watching that auction")
    void broadcastReachesEveryWatcher() throws IOException {
        Session alice = openSession(1);
        Session bob = openSession(2);
        rooms.join(LISTING, alice);
        rooms.join(LISTING, bob);

        rooms.broadcast(LISTING, AuctionEvent.watchers(LISTING, 2));

        assertEquals(2, rooms.watcherCount(LISTING));
        verify(alice.getBasicRemote()).sendText(contains("WATCHERS"));
        verify(bob.getBasicRemote()).sendText(contains("WATCHERS"));
    }

    @Test
    void lastWatcherLeavingCannotDetachAConcurrentJoin() throws Exception {
        Session oldWatcher = openSession(1);
        rooms.join(LISTING, oldWatcher);
        CountDownLatch adding = new CountDownLatch(1);
        CountDownLatch finishJoin = new CountDownLatch(1);
        CountDownLatch leaving = new CountDownLatch(1);
        Session newWatcher = (Session) Proxy.newProxyInstance(Session.class.getClassLoader(),
            new Class<?>[]{Session.class}, (proxy, method, args) -> {
                if (method.getName().equals("hashCode")) {
                    adding.countDown();
                    if (!finishJoin.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Join was not released");
                    }
                    return System.identityHashCode(proxy);
                }
                if (method.getName().equals("equals")) {
                    return proxy == args[0];
                }
                throw new UnsupportedOperationException(method.getName());
            });

        try (var workers = Executors.newFixedThreadPool(2)) {
            Future<?> joined = workers.submit(() -> rooms.join(LISTING, newWatcher));
            try {
                assertTrue(adding.await(5, TimeUnit.SECONDS));
                Future<?> left = workers.submit(() -> {
                    leaving.countDown();
                    rooms.leave(LISTING, oldWatcher);
                });
                assertTrue(leaving.await(5, TimeUnit.SECONDS));
                try {
                    left.get(200, TimeUnit.MILLISECONDS);
                } catch (TimeoutException expected) {
                    // A leave can wait for the join's map update to finish.
                }
                finishJoin.countDown();
                left.get(5, TimeUnit.SECONDS);
                joined.get(5, TimeUnit.SECONDS);
            } finally {
                finishJoin.countDown();
            }
        }
        assertEquals(1, rooms.watcherCount(LISTING));
        assertTrue(rooms.watchers(LISTING).contains(newWatcher));
    }

    @Test
    @DisplayName("a bid on one auction does not reach people watching another")
    void roomsAreSeparate() throws IOException {
        Session here = openSession(1);
        Session elsewhere = openSession(2);
        rooms.join(LISTING, here);
        rooms.join(99, elsewhere);

        rooms.broadcast(LISTING, AuctionEvent.watchers(LISTING, 1));

        verify(here.getBasicRemote()).sendText(anyString());
        verify(elsewhere.getBasicRemote(), never()).sendText(anyString());
    }

    @Test
    @DisplayName("a dead browser is dropped instead of blocking the rest of the room")
    void deadSessionDoesNotStopTheBroadcast() throws IOException {
        Session alive = openSession(1);
        Session dead = openSession(2);
        // The remote is pulled out into a variable first: calling dead.getBasicRemote() inside
        // when(...) nests one stubbed call inside another, which Mockito rejects.
        RemoteEndpoint.Basic deadRemote = dead.getBasicRemote();
        doThrow(new IOException("socket closed")).when(deadRemote).sendText(anyString());
        rooms.join(LISTING, alive);
        rooms.join(LISTING, dead);

        rooms.broadcast(LISTING, AuctionEvent.watchers(LISTING, 2));

        // The live browser still got the message, and the dead one is gone from the room so the
        // next bid does not try it again.
        verify(alive.getBasicRemote()).sendText(anyString());
        assertEquals(1, rooms.watcherCount(LISTING));
    }

    @Test
    @DisplayName("leaving removes the watcher, and the last one out removes the room")
    void leavingEmptiesTheRoom() throws IOException {
        Session session = openSession(1);
        rooms.join(LISTING, session);
        assertEquals(1, rooms.watcherCount(LISTING));

        rooms.leave(LISTING, session);

        assertEquals(0, rooms.watcherCount(LISTING));
        assertTrue(rooms.watchers(LISTING).isEmpty());
    }

    @Test
    @DisplayName("leaving a room that was never joined does nothing")
    void leavingAnUnknownRoomIsHarmless() throws IOException {
        rooms.leave(12345, openSession(1));
        assertEquals(0, rooms.watcherCount(12345));
    }

    @Test
    @DisplayName("a queue message goes only to the user it is for")
    void messageToOneUserSkipsEveryoneElse() throws IOException {
        Session alice = openSession(1);
        Session bob = openSession(2);
        Session guest = openSession(null);
        rooms.join(LISTING, alice);
        rooms.join(LISTING, bob);
        rooms.join(LISTING, guest);

        int sent = rooms.sendToUser(LISTING, 2, AuctionEvent.queueUpdate(LISTING, true, 0, 0,
            "A spot opened up."));

        assertEquals(1, sent);
        verify(bob.getBasicRemote()).sendText(contains("QUEUE_UPDATE"));
        verify(alice.getBasicRemote(), never()).sendText(anyString());
        verify(guest.getBasicRemote(), never()).sendText(anyString());
    }

    @Test
    @DisplayName("the same user on two tabs is told on both")
    void messageReachesEveryTabOfOneUser() throws IOException {
        Session tabOne = openSession(5);
        Session tabTwo = openSession(5);
        rooms.join(LISTING, tabOne);
        rooms.join(LISTING, tabTwo);

        assertEquals(2, rooms.sendToUser(LISTING, 5,
            AuctionEvent.queueUpdate(LISTING, true, 0, 0, "A spot opened up.")));
    }

    @Test
    @DisplayName("closing a room tells everyone and then disconnects them")
    void closingRoomBootsEveryoneOut() throws IOException {
        Session session = openSession(1);
        rooms.join(LISTING, session);

        rooms.closeRoom(LISTING, AuctionEvent.error(LISTING, "Auction ended."));

        verify(session.getBasicRemote()).sendText(contains("Auction ended."));
        // "If on a specific auction page and it finishes, boot the user out of the page."
        verify(session).close(org.mockito.ArgumentMatchers.any());
        assertEquals(0, rooms.watcherCount(LISTING));
    }

    @Test
    @DisplayName("broadcasting into an empty room is harmless")
    void broadcastToEmptyRoomDoesNothing() {
        rooms.broadcast(777, AuctionEvent.watchers(777, 0));
        assertEquals(0, rooms.watcherCount(777));
    }
}
