package edu.usc.team5.model;

import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bid-height rule and the countdown, on their own.
 *
 * These are the parts of an auction a reader is most likely to get wrong by a cent or a second,
 * so they are tested here in isolation before any database or service is involved. The clock is
 * frozen in {@link #freezeClock()} so "30 seconds left" means exactly that and the test cannot
 * fail on a slow machine.
 */
class ListingTest {

    private static final Instant NOW = Instant.parse("2026-11-22T18:00:00Z");

    @BeforeEach
    void freezeClock() {
        Clock.setFixed(NOW);
    }

    @AfterEach
    void unfreezeClock() {
        Clock.reset();
    }

    /** A listing with no bids yet: current price equals the starting price, no leader. */
    private static Listing noBids(String startingPrice, Instant endTime) {
        BigDecimal price = new BigDecimal(startingPrice);
        return new Listing(1, 7, 3, "12B", "4", 2, price, price, null,
            NOW.minus(Duration.ofHours(1)), endTime, ListingStatus.ACTIVE);
    }

    /** A listing someone is already winning at {@code currentPrice}. */
    private static Listing withBid(String startingPrice, String currentPrice, int leaderId,
                                   Instant endTime) {
        return new Listing(1, 7, 3, "12B", "4", 2, new BigDecimal(startingPrice),
            new BigDecimal(currentPrice), leaderId, NOW.minus(Duration.ofHours(1)), endTime,
            ListingStatus.ACTIVE);
    }

    @Test
    @DisplayName("the first bid may match the starting price exactly")
    void firstBidMayEqualStartingPrice() {
        Listing listing = noBids("50.00", NOW.plus(Duration.ofHours(2)));

        assertEquals(new BigDecimal("50.00"), listing.getMinimumAcceptableBid());
        assertTrue(listing.isBidHighEnough(new BigDecimal("50.00")), "$50 on a $50 listing");
        assertTrue(listing.isBidHighEnough(new BigDecimal("50.01")));
        assertFalse(listing.isBidHighEnough(new BigDecimal("49.99")));
    }

    @Test
    @DisplayName("a later bid must beat the current price, not just match it")
    void laterBidMustBeatCurrentPrice() {
        Listing listing = withBid("50.00", "80.00", 9, NOW.plus(Duration.ofHours(2)));

        // From the testing plan: of 79.99, 80.00 and 80.01, only the last should be accepted.
        // Matching the current bid must lose, or two people could both "win" at $80.
        assertFalse(listing.isBidHighEnough(new BigDecimal("79.99")));
        assertFalse(listing.isBidHighEnough(new BigDecimal("80.00")));
        assertTrue(listing.isBidHighEnough(new BigDecimal("80.01")));
        assertEquals(new BigDecimal("80.01"), listing.getMinimumAcceptableBid());
    }

    @Test
    @DisplayName("a bid of exactly one cent more is enough")
    void oneCentIsEnough() {
        Listing listing = withBid("50.00", "55.00", 9, NOW.plus(Duration.ofHours(2)));
        assertTrue(listing.isBidHighEnough(new BigDecimal("55.01")));
    }

    @Test
    @DisplayName("null is never high enough")
    void nullAmountIsRejected() {
        assertFalse(noBids("50.00", NOW.plus(Duration.ofHours(1))).isBidHighEnough(null));
    }

    @Test
    @DisplayName("the countdown counts down, and stops at zero")
    void countdownNeverGoesNegative() {
        Listing ending = noBids("50.00", NOW.plus(Duration.ofSeconds(90)));
        assertEquals(90, ending.getSecondsLeft());
        assertTrue(ending.isActive());

        Clock.advance(Duration.ofSeconds(120));
        assertEquals(0, ending.getSecondsLeft(), "past the end time, not a negative number");
        assertFalse(ending.isActive());
    }

    @Test
    @DisplayName("a closed listing is not active even with time on the clock")
    void closedListingIsNotActive() {
        Listing sold = new Listing(1, 7, 3, "12B", "4", 2, new BigDecimal("50.00"),
            new BigDecimal("90.00"), 9, NOW.minus(Duration.ofHours(1)),
            NOW.plus(Duration.ofHours(1)), ListingStatus.SOLD);

        assertFalse(sold.isActive());
        assertFalse(sold.getStatus().acceptsBids());
    }

    @Test
    @DisplayName("hasBids is driven by the leader, not by the price")
    void hasBidsFollowsTheLeader() {
        // current_price starts at starting_price, so the price alone cannot tell you whether
        // anyone has bid. The presence of a highest bidder is the signal.
        assertFalse(noBids("50.00", NOW.plus(Duration.ofHours(1))).hasBids());
        assertTrue(withBid("50.00", "50.00", 9, NOW.plus(Duration.ofHours(1))).hasBids());
    }
}
