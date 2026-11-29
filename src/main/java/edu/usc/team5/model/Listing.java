package edu.usc.team5.model;

import edu.usc.team5.util.Clock;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/**
 * One row of the Listings table: a seller's tickets up for auction, plus the live state of the
 * auction (current price, who is winning, when it ends).
 *
 * The listing team owns creating listings; the bidding lifecycle only ever moves
 * {@code currentPrice}, {@code highestBidderId}, {@code endTime} and {@code status} forward,
 * and it does that through {@link edu.usc.team5.dao.ListingDAO} inside a transaction, never by
 * mutating an object in memory. The fields here are final for that reason: a Listing is a
 * snapshot of a row, not a live handle on it.
 *
 * <p>{@code currentPrice} starts equal to {@code startingPrice} with {@code highestBidderId}
 * null, which is why "is this bid high enough" differs for the first bid (see
 * {@link #isBidHighEnough}).
 */
public final class Listing {

    private final int listingId;
    private final int sellerId;
    private final int gameId;
    private final String section;
    private final String seatRow;
    private final int quantity;
    private final BigDecimal startingPrice;
    private final BigDecimal currentPrice;
    private final Integer highestBidderId;
    private final Instant startTime;
    private final Instant endTime;
    private final ListingStatus status;

    public Listing(int listingId, int sellerId, int gameId, String section, String seatRow,
                   int quantity, BigDecimal startingPrice, BigDecimal currentPrice,
                   Integer highestBidderId, Instant startTime, Instant endTime,
                   ListingStatus status) {
        this.listingId = listingId;
        this.sellerId = sellerId;
        this.gameId = gameId;
        this.section = section;
        this.seatRow = seatRow;
        this.quantity = quantity;
        this.startingPrice = startingPrice;
        this.currentPrice = currentPrice;
        this.highestBidderId = highestBidderId;
        this.startTime = startTime;
        this.endTime = endTime;
        this.status = status;
    }

    public int getListingId() { return listingId; }
    public int getSellerId() { return sellerId; }
    public int getGameId() { return gameId; }
    public String getSection() { return section; }
    public String getSeatRow() { return seatRow; }
    public int getQuantity() { return quantity; }
    public BigDecimal getStartingPrice() { return startingPrice; }
    public BigDecimal getCurrentPrice() { return currentPrice; }
    public Instant getStartTime() { return startTime; }
    public Instant getEndTime() { return endTime; }
    public ListingStatus getStatus() { return status; }

    /** The user currently winning, or null if nobody has bid yet. */
    public Integer getHighestBidderId() { return highestBidderId; }

    /** True once at least one bid has landed, so {@code currentPrice} is a real bid. */
    public boolean hasBids() {
        return highestBidderId != null;
    }

    /** True while the auction is ACTIVE and its end time is still in the future. */
    public boolean isActive() {
        return status.acceptsBids() && endTime != null && Clock.now().isBefore(endTime);
    }

    /** Whole seconds until the auction ends, or 0 once it has ended. Drives the countdown. */
    public long getSecondsLeft() {
        if (endTime == null) {
            return 0;
        }
        long seconds = Duration.between(Clock.now(), endTime).toSeconds();
        return Math.max(0, seconds);
    }

    /** How long is left, for comparing against the anti-snipe window. Never negative. */
    public Duration getTimeLeft() {
        return Duration.ofSeconds(getSecondsLeft());
    }

    /**
     * The smallest amount that would win right now: the starting price while there are no bids,
     * one cent over the current price once there are.
     */
    public BigDecimal getMinimumAcceptableBid() {
        return hasBids() ? currentPrice.add(new BigDecimal("0.01")) : startingPrice;
    }

    /**
     * Whether {@code amount} beats the current price. The first bid may match the starting
     * price exactly ("$50 or more"); every later bid has to be strictly higher than the bid it
     * is trying to beat, so two people cannot both win at the same number.
     *
     * <p>This is the in-memory copy of the rule for fast feedback and unit tests. The rule that
     * actually decides a bid is the same comparison re-run against the locked row in
     * {@link edu.usc.team5.service.BidService}, because {@code currentPrice} here may already
     * be stale by the time the bid arrives.
     */
    public boolean isBidHighEnough(BigDecimal amount) {
        if (amount == null) {
            return false;
        }
        return amount.compareTo(getMinimumAcceptableBid()) >= 0;
    }
}
