package edu.usc.team5.realtime;

import com.google.gson.JsonParseException;
import edu.usc.team5.model.AuctionSeat;
import edu.usc.team5.model.BidRejection;
import edu.usc.team5.model.BidResult;
import edu.usc.team5.model.Listing;
import edu.usc.team5.service.AuctionRoomService;
import edu.usc.team5.service.BidService;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Json;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.CloseReason;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnMessage;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.PathParam;
import jakarta.websocket.server.ServerEndpoint;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The live auction connection: {@code ws://host/ticket-auction/ws/auctions/42}.
 *
 * This is what makes bids show up for everyone instantly. A browser opens one of these when it
 * lands on an auction page, gets the current state immediately, and from then on is pushed
 * every new bid, every end-time extension, its own queue position, and the final result. No
 * polling, so twenty people watching one auction cost twenty idle sockets rather than twenty
 * requests a second.
 *
 * <p><b>Messages from the browser</b> (JSON, {@code action} picks the handler):
 * <ul>
 *   <li>{@code {"action":"bid","amount":"55.50"}} - place a bid. Answered with BID_PLACED to
 *       the whole room, or BID_REJECTED to just this browser.</li>
 *   <li>{@code {"action":"heartbeat"}} - "still here", so this bidder keeps their seat.</li>
 *   <li>{@code {"action":"state"}} - resend the current state, used after a reconnect.</li>
 * </ul>
 *
 * <p><b>Why bids can come in here rather than only over HTTP.</b> The bid and the broadcast
 * that follows it then happen on one connection with no second round trip, which is what makes
 * the price appear to move the instant someone taps the button. {@link BidService} does the
 * same work either way, and {@code edu.usc.team5.servlet.BidServlet} remains for clients that
 * would rather POST.
 *
 * <p><b>Identity.</b> The bidder is taken from the HTTP session captured during the handshake
 * (see {@link HttpSessionConfigurator}), never from the message, so a browser cannot bid as
 * someone else by editing JSON. A guest may watch but gets told to log in if they try to bid.
 *
 * <p>One instance of this class is created per connection, so the two instance fields below
 * belong to one browser. The services are static because they hold no per-connection state.
 */
@ServerEndpoint(value = "/ws/auctions/{listingId}", configurator = HttpSessionConfigurator.class)
public class AuctionSocket {

    private static final Logger LOG = Logger.getLogger(AuctionSocket.class.getName());

    private static final BidService BIDS = new BidService();
    private static final AuctionRoomService ROOMS = new AuctionRoomService();
    private static final AuctionRooms LIVE = AuctionRooms.get();
    private static final edu.usc.team5.dao.ListingDAO LISTINGS = new edu.usc.team5.dao.ListingDAO();

    /** Which auction this connection is watching. */
    private int listingId;

    /** The logged-in user, or null for a guest watching. */
    private Integer userId;

    @OnOpen
    public void onOpen(Session session, @PathParam("listingId") String listingIdParam) {
        try {
            listingId = Integer.parseInt(listingIdParam);
        } catch (NumberFormatException e) {
            close(session, CloseReason.CloseCodes.CANNOT_ACCEPT, "Unknown auction");
            return;
        }

        userId = userIdFrom(session);
        if (userId != null) {
            session.getUserProperties().put(AuctionRooms.USER_ID, userId);
        }

        LIVE.join(listingId, session);

        try {
            // A logged-in viewer claims a bidding seat as they arrive, or is placed in the
            // queue if the auction is already at its 100-bidder cap. A guest just watches.
            AuctionSeat seat = userId == null ? AuctionSeat.waiting(0, 0)
                                              : ROOMS.join(listingId, userId);
            LIVE.sendTo(session, currentState(seat));
            LIVE.broadcast(listingId, AuctionEvent.watchers(listingId,
                LIVE.watcherCount(listingId)));
        } catch (ApiException e) {
            // The auction closed between the page loading and this connection opening.
            LIVE.sendTo(session, AuctionEvent.error(listingId, e.getMessage()));
            close(session, CloseReason.CloseCodes.NORMAL_CLOSURE, "Auction ended");
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "Could not open auction " + listingId, e);
            LIVE.sendTo(session, AuctionEvent.error(listingId,
                "We could not load this auction. Please refresh."));
        }
    }

    @OnMessage
    public void onMessage(String raw, Session session) {
        if (!hasCurrentSession(session, userId)) {
            LIVE.sendTo(session, AuctionEvent.error(listingId, "Your session ended. Log in to bid."));
            close(session, CloseReason.CloseCodes.VIOLATED_POLICY, "Session ended");
            return;
        }
        ClientMessage message;
        try {
            message = Json.fromJson(raw, ClientMessage.class);
        } catch (JsonParseException e) {
            LIVE.sendTo(session, AuctionEvent.error(listingId, "Could not read that message"));
            return;
        }
        if (message == null || message.action == null) {
            LIVE.sendTo(session, AuctionEvent.error(listingId, "Could not read that message"));
            return;
        }

        switch (message.action) {
            case "bid" -> handleBid(session, message.amount);
            case "heartbeat" -> handleHeartbeat();
            case "state" -> handleState(session);
            default -> LIVE.sendTo(session,
                AuctionEvent.error(listingId, "Unknown action: " + message.action));
        }
    }

    @OnClose
    public void onClose(Session session) {
        LIVE.leave(listingId, session);
        releaseSeat();
        LIVE.broadcast(listingId, AuctionEvent.watchers(listingId, LIVE.watcherCount(listingId)));
    }

    @OnError
    public void onError(Session session, Throwable error) {
        // A dropped connection arrives here rather than at onClose, so the seat has to be
        // released in both places.
        LOG.log(Level.FINE, "Auction socket error on listing " + listingId, error);
        LIVE.leave(listingId, session);
        releaseSeat();
    }

    // ---------------------------------------------------------------- actions

    private void handleBid(Session session, String amountText) {
        if (userId == null) {
            LIVE.sendTo(session, AuctionEvent.error(listingId, "Please log in to bid"));
            return;
        }

        BigDecimal amount;
        try {
            // Parsed from a string, not a JSON number: a double would turn 55.50 into
            // 55.499999999999996 and the cent would be lost before the bid was even judged.
            amount = new BigDecimal(amountText == null ? "" : amountText.trim());
        } catch (NumberFormatException e) {
            LIVE.sendTo(session, AuctionEvent.bidRejected(listingId, BidRejection.INVALID_AMOUNT));
            return;
        }

        try {
            BidResult result = BIDS.placeBid(userId, listingId, amount);
            if (!result.accepted()) {
                LIVE.sendTo(session, AuctionEvent.bidRejected(listingId, result.rejection()));
                return;
            }
            // Everyone watching, including the bidder, sees the same message, so there is one
            // source of truth for the price on every screen.
            LIVE.broadcast(listingId, AuctionEvent.bidPlaced(result, secondsLeft(result)));
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "Bid failed on listing " + listingId, e);
            LIVE.sendTo(session, AuctionEvent.error(listingId,
                "We could not place that bid. Please try again."));
        }
    }

    private void handleHeartbeat() {
        if (userId == null) {
            return;
        }
        try {
            ROOMS.heartbeat(listingId, userId);
        } catch (SQLException e) {
            // Missing one heartbeat costs this user their seat at worst, and the next one fixes
            // it. Not worth interrupting them over.
            LOG.log(Level.FINE, "Heartbeat failed on listing " + listingId, e);
        }
    }

    private void handleState(Session session) {
        try {
            AuctionSeat seat = userId == null ? AuctionSeat.waiting(0, 0)
                                              : ROOMS.seatFor(listingId, userId);
            LIVE.sendTo(session, currentState(seat));
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not resend state for listing " + listingId, e);
        }
    }

    // ---------------------------------------------------------------- helpers

    /** The snapshot sent on connect and on request: price, leader, clock, and this user's seat. */
    private AuctionEvent currentState(AuctionSeat seat) throws SQLException {
        Optional<Listing> listing = LISTINGS.find(listingId);
        if (listing.isEmpty()) {
            return AuctionEvent.error(listingId, "That listing no longer exists");
        }
        Listing l = listing.get();
        return AuctionEvent.state(listingId, l.getCurrentPrice(), l.getHighestBidderId(),
            l.getEndTime(), l.getSecondsLeft(), seat.admitted(), seat.position(),
            seat.queueLength(), LIVE.watcherCount(listingId));
    }

    /**
     * Gives up this user's bidding seat and, if someone was queued behind them, tells that
     * person they can bid now.
     */
    private void releaseSeat() {
        if (userId == null) {
            return;
        }
        try {
            ROOMS.leave(listingId, userId).ifPresent(admission ->
                LIVE.sendToUser(admission.listingId(), admission.userId(),
                    AuctionEvent.queueUpdate(admission.listingId(), true, 0, 0,
                        "A spot opened up. You can bid now.")));
        } catch (SQLException e) {
            // The idle sweeper frees the seat on its next pass, so the queue is not stuck.
            LOG.log(Level.WARNING, "Could not release seat on listing " + listingId, e);
        }
    }

    private long secondsLeft(BidResult result) {
        return Math.max(0, java.time.Duration.between(edu.usc.team5.util.Clock.now(),
            result.endTime()).toSeconds());
    }

    private void close(Session session, CloseReason.CloseCodes code, String why) {
        try {
            session.close(new CloseReason(code, why));
        } catch (IOException e) {
            LOG.log(Level.FINE, "Could not close auction socket", e);
        }
    }

    /** Guests may watch. Signed-in sockets must still belong to the same HTTP session user. */
    static boolean hasCurrentSession(Session socket, Integer connectedUserId) {
        return connectedUserId == null || connectedUserId.equals(userIdFrom(socket));
    }

    /** The logged-in user id from the handshake session, or null for a guest. */
    private static Integer userIdFrom(Session session) {
        Object stored = session.getUserProperties().get(HttpSessionConfigurator.HTTP_SESSION);
        if (!(stored instanceof HttpSession httpSession)) {
            return null;
        }
        try {
            Object id = httpSession.getAttribute(
                edu.usc.team5.servlet.BaseApiServlet.SESSION_USER_ID);
            return id instanceof Integer value ? value : null;
        } catch (IllegalStateException e) {
            // The session expired while the page was open.
            return null;
        }
    }

    /** What a browser sends. Only these two fields; anything else in the JSON is ignored. */
    private static final class ClientMessage {
        private String action;
        /** Sent as a string so the cents survive the trip. */
        private String amount;
    }
}
