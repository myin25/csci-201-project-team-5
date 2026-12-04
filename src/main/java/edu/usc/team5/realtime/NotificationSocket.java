package edu.usc.team5.realtime;

import edu.usc.team5.servlet.BaseApiServlet;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.CloseReason;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One WebSocket per open browser tab of a logged-in user, used only to push that user's
 * notifications to them the moment they happen. Separate from the live-bidding socket
 * ({@link AuctionSocket}), which is per auction; this one follows the user on every page.
 *
 * The server never reads messages from this socket. Which user a socket belongs to comes from
 * the login session (see {@link HttpSessionConfigurator}), the same way AuctionSocket finds the
 * bidder, so a user only ever receives their own notifications.
 */
@ServerEndpoint(value = "/ws/notifications", configurator = HttpSessionConfigurator.class)
public class NotificationSocket {

    /** userId -> that user's open sockets. A user with several tabs has several. */
    private static final Map<Integer, Set<Session>> ONLINE = new ConcurrentHashMap<>();

    private Integer userId;

    @OnOpen
    public void onOpen(Session session) throws IOException {
        userId = userIdFrom(session);
        if (userId == null) {
            session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, "Not logged in"));
            return;
        }
        ONLINE.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
    }

    @OnClose
    public void onClose(Session session) {
        remove(userId, session);
    }

    @OnError
    public void onError(Session session, Throwable error) {
        remove(userId, session);
    }

    /**
     * Sends text to every open tab of this user. Safe to call from any thread.
     *
     * @return true if the user has at least one open tab
     */
    public static boolean pushToUser(int userId, String json) {
        Set<Session> sessions = ONLINE.get(userId);
        if (sessions == null) {
            return false;
        }
        boolean sent = false;
        for (Session session : sessions) {
            if (session.isOpen()) {
                // Async so a slow or dead connection cannot hold up the thread that placed the bid
                session.getAsyncRemote().sendText(json);
                sent = true;
            } else {
                remove(userId, session);
            }
        }
        return sent;
    }

    public static boolean isOnline(int userId) {
        Set<Session> sessions = ONLINE.get(userId);
        return sessions != null && !sessions.isEmpty();
    }

    /** The logged-in user id from the handshake session, or null for a guest. */
    private static Integer userIdFrom(Session session) {
        Object stored = session.getUserProperties().get(HttpSessionConfigurator.HTTP_SESSION);
        if (!(stored instanceof HttpSession httpSession)) {
            return null;
        }
        try {
            Object id = httpSession.getAttribute(BaseApiServlet.SESSION_USER_ID);
            return id instanceof Integer value ? value : null;
        } catch (IllegalStateException e) {
            return null; // the session expired while the page was open
        }
    }

    private static void remove(Integer userId, Session session) {
        if (userId == null) {
            return;
        }
        ONLINE.computeIfPresent(userId, (id, sessions) -> {
            sessions.remove(session);
            return sessions.isEmpty() ? null : sessions;
        });
    }
}
