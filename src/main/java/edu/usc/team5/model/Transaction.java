package edu.usc.team5.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of the Transactions table: the record of a listing changing hands.
 *
 * {@code listing_id} is UNIQUE in the schema, so a listing can only ever be sold once. That
 * constraint is the last line of defence behind the auction closer: even if two threads
 * somehow both tried to settle the same auction, the second INSERT would fail rather than pay
 * the seller twice.
 *
 * @param transactionId primary key
 * @param listingId     the listing that sold
 * @param buyerId       the winning bidder
 * @param sellerId      who listed the tickets
 * @param amount        the winning bid
 * @param paymentStatus PENDING while settling, then COMPLETED or FAILED
 * @param createdAt     when the auction closed
 */
public record Transaction(
        int transactionId,
        int listingId,
        int buyerId,
        int sellerId,
        BigDecimal amount,
        PaymentStatus paymentStatus,
        Instant createdAt) {

    public enum PaymentStatus { PENDING, COMPLETED, FAILED }
}
