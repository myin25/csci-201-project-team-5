package edu.usc.team5.model;

import java.math.BigDecimal;

/**
 * What happened when one auction closed, returned by
 * {@link edu.usc.team5.service.AuctionCloserService#closeListing}.
 *
 * The scheduler and WebSocket broadcast use the ending to report what happened:
 *
 * <ul>
 *   <li>{@code SOLD} - there were bids and the winner's balance covered the price. Money moved
 *       from the winner to the seller, the tickets changed hands, the Transaction is
 *       COMPLETED.</li>
 *   <li>{@code PAYMENT_FAILED} - there were bids, but the winner could not pay (they spent the
 *       balance elsewhere while this auction ran). The Transaction is FAILED and the tickets
 *       stay with the seller.</li>
 *   <li>{@code EXPIRED} - the auction ended without a sale. The tickets go back to the seller.</li>
 *   <li>{@code DUPLICATE_TICKET} - the highest bidder already owns a ticket for the game.</li>
 *   <li>{@code CANCELLED} - an admin removed the listing while it was running. Nothing was
 *       sold; the tickets go back to the seller.</li>
 *   <li>{@code SKIPPED} - the listing was already closed, so this run did nothing. Closing is
 *       therefore safe to re-run, which matters because the scheduler and a last-second bid can
 *       both reach the same listing.</li>
 * </ul>
 */
public record AuctionOutcome(
        Ending ending,
        int listingId,
        Integer winnerId,
        int sellerId,
        BigDecimal amount) {

    public enum Ending { SOLD, PAYMENT_FAILED, EXPIRED, DUPLICATE_TICKET, CANCELLED, SKIPPED }

    public static AuctionOutcome sold(int listingId, int winnerId, int sellerId, BigDecimal amount) {
        return new AuctionOutcome(Ending.SOLD, listingId, winnerId, sellerId, amount);
    }

    public static AuctionOutcome paymentFailed(int listingId, int winnerId, int sellerId,
                                              BigDecimal amount) {
        return new AuctionOutcome(Ending.PAYMENT_FAILED, listingId, winnerId, sellerId, amount);
    }

    public static AuctionOutcome expired(int listingId, int sellerId) {
        return new AuctionOutcome(Ending.EXPIRED, listingId, null, sellerId, null);
    }

    public static AuctionOutcome duplicateTicket(int listingId, int sellerId) {
        return new AuctionOutcome(Ending.DUPLICATE_TICKET, listingId, null, sellerId, null);
    }

    /** An admin removed the listing before it ended. */
    public static AuctionOutcome cancelled(int listingId, int sellerId) {
        return new AuctionOutcome(Ending.CANCELLED, listingId, null, sellerId, null);
    }

    public static AuctionOutcome skipped(int listingId) {
        return new AuctionOutcome(Ending.SKIPPED, listingId, null, 0, null);
    }

    /** True when the listing actually changed hands, so the ticket transfer ran. */
    public boolean isSale() {
        return ending == Ending.SOLD;
    }
}
