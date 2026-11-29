package edu.usc.team5.servlet;

import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.model.Bid;
import edu.usc.team5.model.BidRejection;
import edu.usc.team5.model.BidResult;
import edu.usc.team5.realtime.AuctionEvent;
import edu.usc.team5.realtime.AuctionRooms;
import edu.usc.team5.service.BidService;
import edu.usc.team5.util.Clock;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * HTTP endpoints for bids.
 *
 * <ul>
 *   <li>{@code POST /api/bids} with {@code {"listingId":42,"amount":"55.50"}} - place a bid</li>
 *   <li>{@code GET /api/bids?listingId=42} - the bid history for one auction</li>
 *   <li>{@code GET /api/bids/mine} - the logged-in user's bids, for their dashboard</li>
 * </ul>
 *
 * <p>The auction page normally bids over the WebSocket, because that way the bid and the
 * broadcast that follows share one connection. This endpoint exists so that bidding does not
 * depend on WebSockets working: a browser on a network that blocks them, a test, or curl can
 * POST here and get the same behaviour. Both routes call the same {@link BidService}, so there
 * is one implementation of the rules and no second copy to keep in step.
 *
 * <p>A bid accepted here is still broadcast to everyone watching over their WebSockets, so a
 * mix of WebSocket and HTTP clients on one auction all see the same price.
 */
@WebServlet("/api/bids/*")
public class BidServlet extends BaseApiServlet {

    /** How many recent bids the history returns, newest first. */
    private static final int HISTORY_LIMIT = 50;

    private final BidService bidService = new BidService();
    private final BidDAO bidDao = new BidDAO();

    /** What a browser POSTs. {@code amount} is a string so the cents survive JSON. */
    private static final class PlaceBidRequest {
        private Integer listingId;
        private String amount;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        int bidderId = requireUserId(req);
        PlaceBidRequest body = readJson(req, PlaceBidRequest.class);

        if (body.listingId == null) {
            throw new ApiException(400, "listingId is required");
        }
        BigDecimal amount = parseAmount(body.amount);

        try {
            BidResult result = bidService.placeBid(bidderId, body.listingId, amount);
            if (!result.accepted()) {
                // An expected refusal, not a server fault: the reason carries its own status,
                // so a bid that arrived a second late reads as 409 rather than 500.
                throw reject(result.rejection());
            }

            long secondsLeft = Math.max(0,
                Duration.between(Clock.now(), result.endTime()).toSeconds());
            // Keep WebSocket viewers in step with a bid that came in over HTTP.
            AuctionRooms.get().broadcast(result.listingId(),
                AuctionEvent.bidPlaced(result, secondsLeft));

            writeJson(res, 201, Map.of(
                "bidId", result.bidId(),
                "listingId", result.listingId(),
                "currentPrice", result.currentPrice().toPlainString(),
                "endTime", result.endTime().toString(),
                "extended", result.endTimeExtended(),
                "secondsLeft", secondsLeft));
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        String[] parts = pathParts(req);
        try {
            if (parts.length == 1 && parts[0].equals("mine")) {
                writeJson(res, Map.of("bids", view(bidDao.findByUser(requireUserId(req)))));
                return;
            }

            String listingId = req.getParameter("listingId");
            if (listingId == null) {
                throw new ApiException(400, "listingId is required");
            }
            int id = parseListingId(listingId);
            writeJson(res, Map.of(
                "listingId", id,
                "bidderCount", bidDao.countBidders(id),
                "bids", view(bidDao.findRecentByListing(id, HISTORY_LIMIT))));
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    /**
     * Turns a rejection into the response the frontend reacts to. Kept here rather than on the
     * enum so that {@code model} does not depend on the servlet layer.
     */
    static ApiException reject(BidRejection rejection) {
        return new ApiException(rejection.getStatus(), rejection.getMessage());
    }

    /**
     * Parses the amount from a string.
     *
     * JSON numbers go through {@code double}, where 55.50 becomes 55.499999999999996 and the
     * cent is gone before the bid is even judged. Taking the amount as text and parsing it into
     * a {@link BigDecimal} keeps it exact.
     */
    private static BigDecimal parseAmount(String text) {
        if (text == null || text.isBlank()) {
            throw new ApiException(400, "amount is required");
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            throw reject(BidRejection.INVALID_AMOUNT);
        }
    }

    private static int parseListingId(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(400, "listingId must be a number");
        }
    }

    /** Bids as the frontend wants them: amounts as strings, times as ISO-8601. */
    private static List<Map<String, Object>> view(List<Bid> bids) {
        return bids.stream().map(bid -> Map.<String, Object>of(
            "bidId", bid.getBidId(),
            "listingId", bid.getListingId(),
            "bidderId", bid.getBidderId(),
            "amount", bid.getAmount().toPlainString(),
            "createdAt", bid.getCreatedAt().toString())).toList();
    }
}
