package edu.usc.team5.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of the Bids table: a user's offer on a listing at a point in time.
 *
 * Bids are append-only. A bid is never edited or deleted, so the table doubles as the audit
 * trail for "who was winning when" and for the outbid notifications. Amounts are
 * {@link BigDecimal} because money in {@code double} drifts.
 *
 * <p>{@code createdAt} is DATETIME(3) in the schema: millisecond precision is what breaks ties
 * when two bids for the same amount arrive together.
 */
public final class Bid {

    private final long bidId;
    private final int listingId;
    private final int bidderId;
    private final BigDecimal amount;
    private final Instant createdAt;

    public Bid(long bidId, int listingId, int bidderId, BigDecimal amount, Instant createdAt) {
        this.bidId = bidId;
        this.listingId = listingId;
        this.bidderId = bidderId;
        this.amount = amount;
        this.createdAt = createdAt;
    }

    /** A bid that has not been saved yet, so it has no id. */
    public static Bid forInsert(int listingId, int bidderId, BigDecimal amount, Instant createdAt) {
        return new Bid(0, listingId, bidderId, amount, createdAt);
    }

    public long getBidId() { return bidId; }
    public int getListingId() { return listingId; }
    public int getBidderId() { return bidderId; }
    public BigDecimal getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
}
