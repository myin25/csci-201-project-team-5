package edu.usc.team5.realtime;

import edu.usc.team5.util.Json;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Session;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who is watching which auction, in memory, so a new bid can be pushed to every browser on
 * that auction's page within milliseconds.
 *
 * One "room" per listing. A room holds the open WebSocket sessions, not the bidders: watching
 * is free and unlimited, while bidding needs a seat in AuctionParticipants. Someone in the
 * waiting queue still sits in the room and watches the price move.
 *
 * <p><b>Why this is in memory rather than in the database.</b> A WebSocket session cannot be
 * stored in a table, and the room has exactly the lifetime of the Tomcat process: if the server
 * restarts, every browser reconnects and rebuilds its room from scratch. The durable facts (who
 * holds a bidding seat, who is queued) live in AuctionParticipants and AuctionQueue, which is
 * why those are separate from this.
 *
 * <p><b>Thread safety.</b> Tomcat delivers each WebSocket message on its own thread, so joins,
 * leaves and broadcasts all run concurrently. The outer map and the per-room sets are
 * concurrent, and a broadcast iterating a room while someone joins or leaves is safe because
 * {@code ConcurrentHashMap.newKeySet()} iterators do not throw
 * {@code ConcurrentModificationException}. Sending is also synchronized per session, because
 * two threads writing to the same WebSocket at once corrupts the frame.
 */
public final class AuctionRooms {

    /**
     * Key under which {@link AuctionSocket} stores the logged-in user's id on a session, so a
     * message can be aimed at one person in a room. Absent for a guest, who only watches.
     */
    public static final String USER_ID = "userId";

    private static final AuctionRooms INSTANCE = new AuctionRooms();

    /** listing id to the sessions watching it. A room is removed once its last watcher leaves. */
    private final Map<Integer, Set<Session>> rooms = new ConcurrentHashMap<>();

    private AuctionRooms() {}

    public static AuctionRooms get() {
        return INSTANCE;
    }

    /** Adds a watcher. */
    public void join(int listingId, Session session) {
        rooms.computeIfAbsent(listingId, id -> ConcurrentHashMap.newKeySet()).add(session);
    }

    /** Removes a watcher, and the room itself once it is empty. */
    public void leave(int listingId, Session session) {
        Set<Session> room = rooms.get(listingId);
        if (room == null) {
            return;
        }
        room.remove(session);
        // remove(key, value) only deletes the room if it is still empty at that moment, so a
        // watcher joining right now is not thrown away with it
        if (room.isEmpty()) {
            rooms.remove(listingId, room);
        }
    }

    /** How many browsers are watching this auction. Shown on the page as "18 watching". */
    public int watcherCount(int listingId) {
        Set<Session> room = rooms.get(listingId);
        return room == null ? 0 : room.size();
    }

    /** The sessions watching this auction. Read-only snapshot. */
    public Set<Session> watchers(int listingId) {
        Set<Session> room = rooms.get(listingId);
        return room == null ? Set.of() : Collections.unmodifiableSet(room);
    }

    /**
     * Sends {@code event} as JSON to everyone watching this auction.
     *
     * A browser that has gone away fails to send; that session is dropped from the room instead
     * of letting one dead connection stop the others from being told about the new price.
     */
    public void broadcast(int listingId, AuctionEvent event) {
        Set<Session> room = rooms.get(listingId);
        if (room == null || room.isEmpty()) {
            return;
        }
        String payload = Json.toJson(event);
        for (Session session : room) {
            if (!sendTo(session, payload)) {
                room.remove(session);
            }
        }
    }

    /** Sends {@code event} to one browser, e.g. the reply to its own bid. */
    public boolean sendTo(Session session, AuctionEvent event) {
        return sendTo(session, Json.toJson(event));
    }

    /**
     * Sends {@code event} to one user's browsers in this auction, if any are open.
     *
     * Used to tell a queued bidder that a seat opened up. They may have the page open in two
     * tabs, so every matching session is told; they may also have closed the page, in which
     * case nothing is sent and the saved notification is how they find out.
     *
     * @return how many browsers were reached
     */
    public int sendToUser(int listingId, int userId, AuctionEvent event) {
        Set<Session> room = rooms.get(listingId);
        if (room == null) {
            return 0;
        }
        String payload = Json.toJson(event);
        int sent = 0;
        for (Session session : room) {
            if (Integer.valueOf(userId).equals(session.getUserProperties().get(USER_ID))) {
                if (sendTo(session, payload)) {
                    sent++;
                } else {
                    room.remove(session);
                }
            }
        }
        return sent;
    }

    private boolean sendTo(Session session, String payload) {
        if (session == null || !session.isOpen()) {
            return false;
        }
        try {
            // One writer at a time per session: concurrent sends interleave frames and the
            // browser sees malformed JSON.
            synchronized (session) {
                session.getBasicRemote().sendText(payload);
            }
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        }
    }

    /**
     * Tells everyone the auction is over and then closes the room, which boots them off the
     * page ("if on a specific auction page and it finishes, boot the user out").
     */
    public void closeRoom(int listingId, AuctionEvent finalEvent) {
        broadcast(listingId, finalEvent);
        Set<Session> room = rooms.remove(listingId);
        if (room == null) {
            return;
        }
        CloseReason reason =
            new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, "Auction ended");
        for (Session session : room) {
            try {
                if (session.isOpen()) {
                    session.close(reason);
                }
            } catch (IOException e) {
                // The browser is already gone. Nothing left to clean up.
            }
        }
    }

    /** Tests only: forget every room. */
    void clear() {
        rooms.clear();
    }
}
