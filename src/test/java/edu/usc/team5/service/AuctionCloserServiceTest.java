package edu.usc.team5.service;

import edu.usc.team5.dao.BalanceDAO;
import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.TicketDAO;
import edu.usc.team5.dao.TransactionDAO;
import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.model.PaymentStatus;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The three ways an auction ends, and the guards that keep closing safe to run twice.
 *
 * Mocked DAOs, so these run without a database: {@code closeLocked} is called directly because
 * {@code closeListing} only wraps it in a transaction.
 *
 * <p>The money is what matters here. Each test checks not just the status that came out but
 * that the balances moved, or did not, in the right direction: a sale that charges a buyer
 * without paying the seller would still produce a SOLD listing, and only the verifications
 * below would catch it.
 */
class AuctionCloserServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T20:00:00Z");
    private static final int LISTING = 1;
    private static final int SELLER = 7;
    private static final int WINNER = 42;
    private static final BigDecimal PRICE = new BigDecimal("85.00");

    private ListingDAO listings;
    private BidDAO bids;
    private BalanceDAO balances;
    private TicketDAO tickets;
    private TransactionDAO transactions;
    private AuctionRoomService rooms;
    private AuctionNotifier notifier;
    private Connection conn;
    private AuctionCloserService closer;

    @BeforeEach
    void setUp() throws SQLException {
        Clock.setFixed(NOW);

        listings = mock(ListingDAO.class);
        bids = mock(BidDAO.class);
        balances = mock(BalanceDAO.class);
        tickets = mock(TicketDAO.class);
        transactions = mock(TransactionDAO.class);
        rooms = mock(AuctionRoomService.class);
        notifier = mock(AuctionNotifier.class);
        conn = mock(Connection.class);
        closer = new AuctionCloserService(listings, bids, balances, tickets, transactions, rooms,
            notifier);

        when(transactions.create(any(), anyInt(), anyInt(), anyInt(), any(), any(), any()))
            .thenReturn(500L);
        when(bids.findOtherBidderIds(any(), anyInt(), any())).thenReturn(List.of());
        when(listings.finish(any(), anyInt(), any())).thenReturn(1);
        when(tickets.transferListedTicket(conn, LISTING, SELLER, WINNER)).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    @Test
    @DisplayName("One listing that fails to close does not stop the others")
    void oneFailingListingDoesNotBlockTheRest() throws SQLException {
        when(listings.findDueForClosing(any(), anyInt())).thenReturn(List.of(1, 2, 3));
        AuctionCloserService failsOnOne = new AuctionCloserService(listings, bids, balances,
                tickets, transactions, rooms, notifier) {
            @Override
            public AuctionOutcome closeListing(int listingId) throws SQLException {
                if (listingId == 1) {
                    throw new SQLException("deadlock detected", "40P01");
                }
                return AuctionOutcome.expired(listingId, SELLER);
            }
        };
        java.util.logging.Logger log =
            java.util.logging.Logger.getLogger(AuctionCloserService.class.getName());
        java.util.logging.Level before = log.getLevel();
        log.setLevel(java.util.logging.Level.OFF); // keep the expected error out of test output
        try {
            List<AuctionOutcome> closed = failsOnOne.closeDueAuctions();
            assertEquals(List.of(2, 3), closed.stream().map(AuctionOutcome::listingId).toList());
        } finally {
            log.setLevel(before);
        }
    }

    @Test
    @DisplayName("A listing that failed to close waits a minute before the next try")
    void failingListingIsRetriedAfterAPauseNotEverySweep() throws SQLException {
        when(listings.findDueForClosing(any(), anyInt())).thenReturn(List.of(1));
        java.util.concurrent.atomic.AtomicInteger attempts =
            new java.util.concurrent.atomic.AtomicInteger();
        AuctionCloserService alwaysFails = new AuctionCloserService(listings, bids, balances,
                tickets, transactions, rooms, notifier) {
            @Override
            public AuctionOutcome closeListing(int listingId) throws SQLException {
                attempts.incrementAndGet();
                throw new SQLException("Expected one listed ticket for auction 1, transferred 0");
            }
        };
        java.util.logging.Logger log =
            java.util.logging.Logger.getLogger(AuctionCloserService.class.getName());
        java.util.logging.Level before = log.getLevel();
        log.setLevel(java.util.logging.Level.OFF);
        try {
            alwaysFails.closeDueAuctions();
            assertEquals(1, attempts.get());

            Clock.setFixed(NOW.plusSeconds(2)); // the next sweep
            alwaysFails.closeDueAuctions();
            assertEquals(1, attempts.get(), "should not retry two seconds later");

            Clock.setFixed(NOW.plus(AuctionCloserService.RETRY_DELAY));
            alwaysFails.closeDueAuctions();
            assertEquals(2, attempts.get(), "should retry once the pause is over");
        } finally {
            log.setLevel(before);
        }
    }

    // ---------------------------------------------------------------- fixtures

    private Listing ended(Integer leaderId, String currentPrice, ListingStatus status) {
        return new Listing(LISTING, SELLER, 3, "12B", "4", 1, new BigDecimal("50.00"),
            new BigDecimal(currentPrice), leaderId, NOW.minus(Duration.ofHours(2)),
            NOW.minus(Duration.ofSeconds(1)), status);
    }

    private void listingIs(Listing listing) throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(listing));
    }

    @Test
    void legacyBundleExpiresAndReturnsTicketsWithoutChargingTheBidder() throws SQLException {
        listingIs(new Listing(LISTING, SELLER, 3, "12B", "4", 2, new BigDecimal("50.00"),
            PRICE, WINNER, NOW.minusSeconds(300), NOW.minusSeconds(1), ListingStatus.ACTIVE));
        when(bids.findOtherBidderIds(conn, LISTING, null)).thenReturn(List.of(WINNER));

        assertEquals(AuctionOutcome.Ending.EXPIRED, closer.closeLocked(conn, LISTING).ending());
        verify(tickets).returnToSeller(conn, LISTING, SELLER);
        verify(notifier).bundleExpired(conn, WINNER, LISTING);
        verifyNoInteractions(transactions, balances);
    }

    @Test
    void olderWinningBidDoesNotBuyASecondTicketForTheSameGame() throws SQLException {
        listingIs(ended(WINNER, "85.00", ListingStatus.ACTIVE));
        when(tickets.countOwnedForGame(conn, WINNER, 3)).thenReturn(1L);

        assertEquals(AuctionOutcome.Ending.DUPLICATE_TICKET, closer.closeLocked(conn, LISTING).ending());
        verify(listings).finish(conn, LISTING, ListingStatus.EXPIRED);
        verify(tickets).returnToSeller(conn, LISTING, SELLER);
        verify(notifier).duplicateTicket(conn, WINNER, LISTING);
        verifyNoInteractions(transactions);
        verify(balances, never()).debitIfSufficient(any(), anyInt(), any());
    }

    // ---------------------------------------------------------------- sold

    @Test
    @DisplayName("a won auction charges the winner, pays the seller and moves the tickets")
    void soldAuctionSettlesEveryWay() throws SQLException {
        listingIs(ended(WINNER, "85.00", ListingStatus.ACTIVE));
        when(balances.debitIfSufficient(conn, WINNER, PRICE)).thenReturn(true);

        AuctionOutcome outcome = closer.closeLocked(conn, LISTING);

        assertEquals(AuctionOutcome.Ending.SOLD, outcome.ending());
        assertTrue(outcome.isSale());
        assertEquals(Integer.valueOf(WINNER), outcome.winnerId());
        assertEquals(PRICE, outcome.amount());

        // The money leaves the winner and arrives with the seller: both halves, same amount.
        verify(balances).debitIfSufficient(conn, WINNER, PRICE);
        verify(balances).credit(conn, SELLER, PRICE);
        verify(tickets).transferListedTicket(conn, LISTING, SELLER, WINNER);
        verify(tickets, never()).returnToSeller(any(), anyInt(), anyInt());
        verify(listings).finish(conn, LISTING, ListingStatus.SOLD);
        verify(transactions).updateStatus(conn, 500L, PaymentStatus.COMPLETED);
        verify(notifier).won(conn, WINNER, LISTING, PRICE);
        verify(notifier).sold(conn, SELLER, LISTING, PRICE);
        // The seats and the queue go with the auction.
        verify(rooms).closeRoom(conn, LISTING);
    }

    @Test
    @DisplayName("the sale is recorded as pending before any money moves")
    void transactionIsWrittenBeforeTheMoneyMoves() throws SQLException {
        listingIs(ended(WINNER, "85.00", ListingStatus.ACTIVE));
        when(balances.debitIfSufficient(conn, WINNER, PRICE)).thenReturn(true);

        closer.closeLocked(conn, LISTING);

        // Order matters: a crash between the two leaves a PENDING record rather than money
        // moved with nothing to show for it.
        InOrder order = inOrder(transactions, balances);
        order.verify(transactions).create(conn, LISTING, WINNER, SELLER, PRICE,
            PaymentStatus.PENDING, NOW);
        order.verify(balances).debitIfSufficient(conn, WINNER, PRICE);
    }

    @Test
    @DisplayName("everyone who bid and lost is told, and the winner is not told twice")
    void losersAreNotified() throws SQLException {
        listingIs(ended(WINNER, "85.00", ListingStatus.ACTIVE));
        when(balances.debitIfSufficient(conn, WINNER, PRICE)).thenReturn(true);
        when(bids.findOtherBidderIds(conn, LISTING, WINNER)).thenReturn(List.of(11, 12, 13));

        closer.closeLocked(conn, LISTING);

        verify(notifier).lostAuction(conn, 11, LISTING);
        verify(notifier).lostAuction(conn, 12, LISTING);
        verify(notifier).lostAuction(conn, 13, LISTING);
        verify(notifier, never()).lostAuction(conn, WINNER, LISTING);
        verify(notifier, times(1)).won(conn, WINNER, LISTING, PRICE);
    }

    // ---------------------------------------------------------------- payment failed

    @Test
    @DisplayName("a winner who cannot pay keeps nothing and the seller keeps the tickets")
    void paymentFailureLeavesTheSellerWhole() throws SQLException {
        // This is the case BidService allows: it checks a balance without reserving it, so the
        // money can be gone by the time this auction closes.
        listingIs(ended(WINNER, "85.00", ListingStatus.ACTIVE));
        when(balances.debitIfSufficient(conn, WINNER, PRICE)).thenReturn(false);

        AuctionOutcome outcome = closer.closeLocked(conn, LISTING);

        assertEquals(AuctionOutcome.Ending.PAYMENT_FAILED, outcome.ending());
        assertFalse(outcome.isSale());

        // Above all: the seller must not be paid money that was never taken.
        verify(balances, never()).credit(any(), anyInt(), any());
        verify(tickets, never()).transferListedTicket(any(), anyInt(), anyInt(), anyInt());
        verify(tickets).returnToSeller(conn, LISTING, SELLER);
        verify(transactions).updateStatus(conn, 500L, PaymentStatus.FAILED);
        verify(listings).finish(conn, LISTING, ListingStatus.EXPIRED);
        verify(notifier).paymentFailed(conn, WINNER, LISTING, PRICE);
        verify(notifier).expired(conn, SELLER, LISTING);
        verify(notifier, never()).won(any(), anyInt(), anyInt(), any());
    }

    // ---------------------------------------------------------------- expired

    @Test
    @DisplayName("an auction nobody bid on returns the tickets to the seller")
    void unsoldAuctionExpires() throws SQLException {
        listingIs(ended(null, "50.00", ListingStatus.ACTIVE));

        AuctionOutcome outcome = closer.closeLocked(conn, LISTING);

        assertEquals(AuctionOutcome.Ending.EXPIRED, outcome.ending());
        verify(listings).finish(conn, LISTING, ListingStatus.EXPIRED);
        verify(tickets).returnToSeller(conn, LISTING, SELLER);
        verify(notifier).expired(conn, SELLER, LISTING);
        // No bids means no sale: nothing should reach the money or the transactions table.
        verifyNoInteractions(transactions);
        verify(balances, never()).debitIfSufficient(any(), anyInt(), any());
    }

    // ---------------------------------------------------------------- the guards

    @Test
    @DisplayName("closing an auction twice does nothing the second time")
    void closingIsSafeToRunTwice() throws SQLException {
        // What the second sweep sees: the listing has already left ACTIVE.
        listingIs(ended(WINNER, "85.00", ListingStatus.SOLD));

        AuctionOutcome outcome = closer.closeLocked(conn, LISTING);

        assertEquals(AuctionOutcome.Ending.SKIPPED, outcome.ending());
        verifyNoInteractions(transactions);
        verify(balances, never()).debitIfSufficient(any(), anyInt(), any());
        verify(balances, never()).credit(any(), anyInt(), any());
        verify(listings, never()).finish(any(), anyInt(), any());
        verify(rooms, never()).closeRoom(any(), anyInt());
    }

    @Test
    @DisplayName("an auction extended past its old end time is left running")
    void stillRunningAuctionIsLeftAlone() throws SQLException {
        // A last-second bid pushed the end time out between the sweep picking this listing up
        // and the lock being granted. Closing it now would be closing it early.
        Listing extended = new Listing(LISTING, SELLER, 3, "12B", "4", 2,
            new BigDecimal("50.00"), PRICE, WINNER, NOW.minus(Duration.ofHours(2)),
            NOW.plus(Duration.ofMinutes(3)), ListingStatus.ACTIVE);
        listingIs(extended);

        assertEquals(AuctionOutcome.Ending.SKIPPED, closer.closeLocked(conn, LISTING).ending());
        verify(listings, never()).finish(any(), anyInt(), any());
        verifyNoInteractions(transactions);
    }

    @Test
    @DisplayName("a listing that has vanished is skipped, not a crash")
    void missingListingIsSkipped() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.empty());

        assertEquals(AuctionOutcome.Ending.SKIPPED, closer.closeLocked(conn, LISTING).ending());
        verifyNoInteractions(transactions);
    }
}
