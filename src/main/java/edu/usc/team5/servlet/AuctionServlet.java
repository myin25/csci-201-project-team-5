package edu.usc.team5.servlet;

import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;

import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.model.AuctionSeat;
import edu.usc.team5.model.Listing;
import edu.usc.team5.realtime.AuctionEvent;
import edu.usc.team5.realtime.AuctionRooms;
import edu.usc.team5.service.AuctionRoomService;
import edu.usc.team5.service.BidService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/**
 * HTTP endpoints for the live state of one auction, and for the bidder seats.
 *
 * <ul>
 *   <li>{@code GET  /api/auctions/{id}} - price, leader, countdown, bidder count, and whether
 *       the caller holds a bidding seat. What the auction page loads before its WebSocket is
 *       up, and the fallback for a browser where WebSockets are blocked.</li>
 *   <li>{@code POST /api/auctions/{id}/join} - claim a bidding seat, or join the waiting queue
 *       if the auction already holds its 100 bidders</li>
 *   <li>{@code POST /api/auctions/{id}/leave} - give up the seat, letting the next person in</li>
 *   <li>{@code POST /api/auctions/{id}/heartbeat} - "still here", so the seat is not swept</li>
 * </ul>
 *
 * <p>The seat endpoints mirror what {@code AuctionSocket} does on connect and disconnect. They
 * are separate so that joining an auction does not depend on WebSockets working, and so the
 * queue can be exercised from tests and from curl.
 *
 * <p>Reading an auction needs no login: a guest browsing the marketplace sees live prices and
 * countdowns. Everything that touches a seat needs one, because a seat belongs to a user.
 */
@WebServlet("/api/auctions/*")
public class AuctionServlet extends BaseApiServlet {

    private final ListingDAO listings;
    private final BidDAO bids = new BidDAO();
    private final AuctionRoomService rooms = new AuctionRoomService();
    private final UserDAO users = new UserDAO();

    public AuctionServlet() {
        this(new ListingDAO());
    }

    AuctionServlet(ListingDAO listings) {
        this.listings = listings;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        int listingId = pathId(req, 0);
        try {
            Listing listing = listings.find(listingId)
                .orElseThrow(() -> new ApiException(404, "That listing no longer exists"));

            Map<String, Object> body = new HashMap<>();
            Integer userId = currentUserId(req);
            body.put("listingId", listing.getListingId());
            body.put("currentPrice", listing.getCurrentPrice().toPlainString());
            body.put("highestBidderId", listing.getHighestBidderId());
            body.put("isHighestBidder", userId != null && userId.equals(listing.getHighestBidderId()));
            body.put("status", listing.getStatus().name());
            body.put("secondsLeft", listing.getSecondsLeft());
            body.put("active", listing.isActive());
            res.setHeader("Cache-Control", "no-store");
            if ("summary".equals(req.getParameter("view"))) {
                writeJson(res, body);
                return;
            }

            body.put("sellerId", listing.getSellerId());
            body.put("gameId", listing.getGameId());
            body.put("section", listing.getSection());
            body.put("row", listing.getSeatRow());
            body.put("quantity", listing.getQuantity());
            body.put("startingPrice", listing.getStartingPrice().toPlainString());
            body.put("minimumBid", listing.getMinimumAcceptableBid().toPlainString());
            body.put("endTime", listing.getEndTime().toString());
            body.put("bidderCount", bids.countBidders(listingId));
            body.put("watchers", AuctionRooms.get().watcherCount(listingId));
            body.put("maxBidders", AuctionRoomService.MAX_PARTICIPANTS);
            body.put("antiSnipeSeconds", BidService.ANTI_SNIPE_WINDOW.toSeconds());
            body.put("heartbeatSeconds", AuctionRoomService.HEARTBEAT_SECONDS);

            if (userId != null) {
                AuctionSeat seat = rooms.seatFor(listingId, userId);
                body.put("admitted", seat.admitted());
                body.put("queuePosition", seat.position());
                body.put("queueLength", seat.queueLength());
                body.put("isSeller", listing.getSellerId() == userId);
                body.put("verified", users.findById(userId).filter(User::verified).isPresent());
                // Admins get a "Remove listing" button on the auction page
                body.put("isAdmin", "ADMIN".equals(currentRole(req)));
            }
            writeJson(res, body);
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        int listingId = pathId(req, 0);
        int userId = requireUserId(req);
        String action = action(req);

        try {
            switch (action) {
                case "join" -> {
                    AuctionSeat seat = rooms.join(listingId, userId);
                    writeJson(res, seatBody(seat));
                }
                case "leave" -> {
                    // Whoever moves up is told over their own WebSocket, so a queued bidder
                    // finds out the moment a seat frees rather than on their next poll.
                    rooms.leave(listingId, userId).ifPresent(admission ->
                        AuctionRooms.get().sendToUser(admission.listingId(), admission.userId(),
                            AuctionEvent.queueUpdate(admission.listingId(), true, 0, 0,
                                "A spot opened up. You can bid now.")));
                    writeJson(res, Map.of("left", true));
                }
                case "heartbeat" -> {
                    rooms.heartbeat(listingId, userId);
                    writeJson(res, Map.of("ok", true));
                }
                default -> throw new ApiException(404, "Not found");
            }
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    private static Map<String, Object> seatBody(AuctionSeat seat) {
        return Map.of(
            "admitted", seat.admitted(),
            "queuePosition", seat.position(),
            "queueLength", seat.queueLength(),
            "maxBidders", AuctionRoomService.MAX_PARTICIPANTS);
    }

    /** The word after the listing id: "join", "leave" or "heartbeat". */
    private String action(HttpServletRequest req) {
        String[] parts = pathParts(req);
        if (parts.length < 2) {
            throw new ApiException(404, "Not found");
        }
        return parts[1];
    }
}
