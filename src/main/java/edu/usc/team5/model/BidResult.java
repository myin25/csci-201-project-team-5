package edu.usc.team5.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * What came back from {@link edu.usc.team5.service.BidService#placeBid}.
 *
 * A bid either wins the lead or it does not, and the caller needs the new auction state either
 * way. On success this carries the figures the page and the WebSocket broadcast both show: the
 * new price, who holds it, the (possibly extended) end time, and whether the anti-snipe rule
 * pushed that end time out.
 *
 * <p>On failure the {@link #rejection()} says why; everything else is null. Servlets throw
 * {@code rejection().toApiException()} rather than inspecting the fields.
 */
public record BidResult(
        boolean accepted,
        BidRejection rejection,
        long bidId,
        int listingId,
        Integer highestBidderId,
        BigDecimal currentPrice,
        Instant endTime,
        boolean endTimeExtended,
        Integer outbidUserId) {

    /**
     * A bid that took the lead.
     *
     * @param outbidUserId who just lost the lead, or null if this was the first bid. The caller
     *                     uses it to send exactly one OUTBID notification.
     */
    public static BidResult accepted(long bidId, int listingId, int bidderId,
                                     BigDecimal currentPrice, Instant endTime,
                                     boolean endTimeExtended, Integer outbidUserId) {
        return new BidResult(true, null, bidId, listingId, bidderId, currentPrice, endTime,
            endTimeExtended, outbidUserId);
    }

    public static BidResult rejected(BidRejection rejection) {
        return new BidResult(false, rejection, 0, 0, null, null, null, false, null);
    }
}
