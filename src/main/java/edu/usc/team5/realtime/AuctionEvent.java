package edu.usc.team5.realtime;

import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.BidRejection;
import edu.usc.team5.model.BidResult;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One message pushed to a browser over the auction WebSocket.
 *
 * Every message is this one shape, so the JavaScript is a single switch on {@code type} and
 * there is one place to look when the wire format changes. Gson leaves null fields out, so a
 * message only carries the fields its type needs.
 *
 * <p>Message types, and what the page does with each:
 * <ul>
 *   <li>{@code STATE} - sent once on connect: the current price, leader, end time and whether
 *       this viewer holds a bidding seat. The page renders itself from this instead of a
 *       separate HTTP call that could disagree with it.</li>
 *   <li>{@code BID_PLACED} - a new highest bid. Broadcast to the whole room; everyone redraws
 *       the price and restarts the countdown from {@code endTime}.</li>
 *   <li>{@code BID_REJECTED} - sent only to the browser whose bid lost, with the reason.</li>
 *   <li>{@code AUCTION_ENDED} - broadcast as the room closes. The page stops the countdown and
 *       shows who won.</li>
 *   <li>{@code QUEUE_UPDATE} - this viewer's place in the waiting queue changed, or a seat
 *       opened up and they can now bid.</li>
 *   <li>{@code WATCHERS} - how many browsers are on the page, for the "18 watching" line.</li>
 * </ul>
 *
 * @param type            which message this is
 * @param listingId       the auction the message is about
 * @param currentPrice    the new highest bid, for BID_PLACED and STATE
 * @param highestBidderId who is winning, or null if nobody has bid
 * @param endTime         when the auction ends, including any anti-snipe extension
 * @param extended        true when this bid pushed the end time out, so the page can say so
 * @param secondsLeft     countdown seed, so a browser with a wrong clock still counts correctly
 * @param admitted        whether this viewer holds a bidding seat (STATE and QUEUE_UPDATE)
 * @param queuePosition   their place in line, or 0 when admitted
 * @param queueLength     how many are waiting in total
 * @param watchers        how many browsers are watching
 * @param reason          why a bid was rejected, as a {@link BidRejection} name
 * @param message         a sentence to show the user
 */
public record AuctionEvent(
        Type type,
        int listingId,
        BigDecimal currentPrice,
        Integer highestBidderId,
        Instant endTime,
        Boolean extended,
        Long secondsLeft,
        Boolean admitted,
        Integer queuePosition,
        Integer queueLength,
        Integer watchers,
        String reason,
        String message) {

    public enum Type {
        STATE, BID_PLACED, BID_REJECTED, AUCTION_ENDED, QUEUE_UPDATE, WATCHERS
    }

    /** The snapshot a browser gets the moment it connects. */
    public static AuctionEvent state(int listingId, BigDecimal currentPrice,
                                     Integer highestBidderId, Instant endTime, long secondsLeft,
                                     boolean admitted, int queuePosition, int queueLength,
                                     int watchers) {
        return new AuctionEvent(Type.STATE, listingId, currentPrice, highestBidderId, endTime,
            false, secondsLeft, admitted, queuePosition, queueLength, watchers, null, null);
    }

    /** A new highest bid, broadcast to the room. */
    public static AuctionEvent bidPlaced(BidResult result, long secondsLeft) {
        return new AuctionEvent(Type.BID_PLACED, result.listingId(), result.currentPrice(),
            result.highestBidderId(), result.endTime(), result.endTimeExtended(), secondsLeft,
            null, null, null, null, null,
            result.endTimeExtended() ? "Bid near the end: the auction was extended" : null);
    }

    /** Why this browser's own bid did not take the lead. */
    public static AuctionEvent bidRejected(int listingId, BidRejection rejection) {
        return new AuctionEvent(Type.BID_REJECTED, listingId, null, null, null, null, null, null,
            null, null, null, rejection.name(), rejection.getMessage());
    }

    /** A plain message for this browser, when nothing structured fits (bad input, for example). */
    public static AuctionEvent error(int listingId, String message) {
        return new AuctionEvent(Type.BID_REJECTED, listingId, null, null, null, null, null, null,
            null, null, null, BidRejection.INVALID_AMOUNT.name(), message);
    }

    /** The auction is over. Sent as the room closes. */
    public static AuctionEvent auctionEnded(AuctionOutcome outcome, String message) {
        return new AuctionEvent(Type.AUCTION_ENDED, outcome.listingId(), outcome.amount(),
            outcome.winnerId(), null, null, 0L, null, null, null, null,
            outcome.ending().name(), message);
    }

    /** This viewer's queue position changed, or they were let in. */
    public static AuctionEvent queueUpdate(int listingId, boolean admitted, int queuePosition,
                                           int queueLength, String message) {
        return new AuctionEvent(Type.QUEUE_UPDATE, listingId, null, null, null, null, null,
            admitted, queuePosition, queueLength, null, null, message);
    }

    /** How many browsers are on the page now. */
    public static AuctionEvent watchers(int listingId, int watchers) {
        return new AuctionEvent(Type.WATCHERS, listingId, null, null, null, null, null, null,
            null, null, watchers, null, null);
    }
}
