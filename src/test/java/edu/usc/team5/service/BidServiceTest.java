package edu.usc.team5.service;

import edu.usc.team5.dao.BalanceDAO;
import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.TicketDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.AuctionSeat;
import edu.usc.team5.model.Bid;
import edu.usc.team5.model.BidRejection;
import edu.usc.team5.model.BidResult;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Every way a bid can be refused, and what happens when one is accepted.
 *
 * These are unit tests: the DAOs are mocks, so there is no database and no Tomcat, and each
 * test sets up exactly the situation it is about. {@code placeBidLocked} is called directly
 * because {@code placeBid} only wraps it in a transaction, and a transaction needs a real
 * connection pool.
 *
 * <p>What a mock cannot prove is that the row lock serialises two real threads; that needs a
 * database, and {@code BidConcurrencyIntegrationTest} covers it against one. What these tests
 * do prove is that given a particular state of the locked row, the right decision comes out,
 * including the three the testing plan calls out: a bid that is too low, a bid on an auction
 * that has ended, and a listing that does not exist.
 */
class BidServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T18:00:00Z");
    private static final int SELLER = 7;
    private static final int BIDDER = 42;
    private static final int LISTING = 1;
    private static final int GAME = 3;

    private ListingDAO listings;
    private BidDAO bids;
    private BalanceDAO balances;
    private TicketDAO tickets;
    private AuctionRoomService rooms;
    private AuctionNotifier notifier;
    private Connection conn;
    private BidService service;
    private UserDAO users;

    @BeforeEach
    void setUp() throws SQLException {
        Clock.setFixed(NOW);

        listings = mock(ListingDAO.class);
        bids = mock(BidDAO.class);
        balances = mock(BalanceDAO.class);
        tickets = mock(TicketDAO.class);
        rooms = mock(AuctionRoomService.class);
        notifier = mock(AuctionNotifier.class);
        conn = mock(Connection.class);
        users = mock(UserDAO.class);
        service = new BidService(listings, bids, balances, tickets, rooms, notifier, users);

        // The happy path by default. Each test changes only the one thing it is about, so the
        // reason a bid was refused is never in doubt.
        when(rooms.joinLocked(any(), anyInt(), anyInt())).thenReturn(AuctionSeat.admitted(0));
        when(tickets.countOwnedForGame(any(), anyInt(), anyInt())).thenReturn(0L);
        when(balances.findForUpdate(any(Connection.class), anyInt()))
            .thenReturn(Optional.of(new BigDecimal("500.00")));
        when(balances.heldForWinningBids(any(), anyInt())).thenReturn(BigDecimal.ZERO);
        when(users.isVerified(conn, BIDDER)).thenReturn(true);
        when(listings.gameKickoff(conn, GAME)).thenReturn(NOW.plus(Duration.ofDays(1)));
        when(listings.applyBid(any(), anyInt(), anyInt(), any(), any())).thenReturn(1);
        when(bids.save(any(), any())).thenReturn(99L);
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    // ---------------------------------------------------------------- fixtures

    private Listing listing(String currentPrice, Integer leaderId, Instant endTime,
                            ListingStatus status) {
        BigDecimal price = new BigDecimal(currentPrice);
        return new Listing(LISTING, SELLER, GAME, "12B", "4", 1, new BigDecimal("50.00"), price,
            leaderId, NOW.minus(Duration.ofHours(1)), endTime, status);
    }

    /** An ordinary running auction at $80, led by user 9, with an hour left. */
    private void auctionAtEighty() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(
            Optional.of(listing("80.00", 9, NOW.plus(Duration.ofHours(1)), ListingStatus.ACTIVE)));
    }

    private BidResult bid(String amount) throws SQLException {
        return service.placeBidLocked(conn, BIDDER, LISTING, new BigDecimal(amount));
    }

    @Test
    void legacyBundleCannotAcceptMoreBids() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            new Listing(LISTING, SELLER, GAME, "12B", "4", 2, new BigDecimal("50.00"),
                new BigDecimal("50.00"), null, NOW, NOW.plusSeconds(60), ListingStatus.ACTIVE)));

        assertSame(BidRejection.INVALID_LISTING_QUANTITY, bid("50.00").rejection());
        verify(bids, never()).save(any(), any());
    }

    // ---------------------------------------------------------------- accepted

    @Test
    @DisplayName("a higher bid takes the lead, is saved, and outbids the previous leader")
    void higherBidWins() throws SQLException {
        auctionAtEighty();

        BidResult result = bid("85.00");

        assertTrue(result.accepted());
        assertEquals(99L, result.bidId());
        assertEquals(new BigDecimal("85.00"), result.currentPrice());
        assertEquals(Integer.valueOf(BIDDER), result.highestBidderId());
        assertEquals(Integer.valueOf(9), result.outbidUserId(), "the user who just lost the lead");

        verify(listings).applyBid(conn, LISTING, BIDDER, new BigDecimal("85.00"),
            NOW.plus(Duration.ofHours(1)));
        verify(bids).save(eq(conn), any(Bid.class));
        // Exactly one outbid notice, to the person who was leading and nobody else.
        verify(notifier, times(1)).outbid(conn, 9, LISTING, new BigDecimal("85.00"));
    }

    @Test
    @DisplayName("the first bid on a listing matches the starting price and outbids nobody")
    void firstBidOutbidsNobody() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("50.00", null, NOW.plus(Duration.ofHours(1)), ListingStatus.ACTIVE)));

        BidResult result = bid("50.00");

        assertTrue(result.accepted(), "$50 on a $50 listing with no bids");
        assertNull(result.outbidUserId());
        verify(notifier, never()).outbid(any(), anyInt(), anyInt(), any());
    }

    // ---------------------------------------------------------------- the anti-snipe rule

    @Test
    @DisplayName("a bid in the last three minutes pushes the end time out")
    void lateBidExtendsTheAuction() throws SQLException {
        // 40 seconds left: inside the window, so the auction must not be won by sniping.
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("80.00", 9, NOW.plus(Duration.ofSeconds(40)), ListingStatus.ACTIVE)));

        BidResult result = bid("85.00");

        assertTrue(result.accepted());
        assertTrue(result.endTimeExtended());
        assertEquals(NOW.plus(BidService.ANTI_SNIPE_WINDOW), result.endTime(),
            "a full window from now, so everyone has time to answer");
    }

    @Test
    void lateBidCannotExtendPastKickoff() throws SQLException {
        Instant kickoff = NOW.plusSeconds(90);
        when(listings.gameKickoff(conn, GAME)).thenReturn(kickoff);
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("80.00", 9, NOW.plusSeconds(40), ListingStatus.ACTIVE)));

        BidResult result = bid("85.00");
        assertTrue(result.accepted());
        assertEquals(kickoff, result.endTime());
    }

    @Test
    void bidAtKickoffIsRefusedEvenWhenAnOldAuctionHasALaterEndTime() throws SQLException {
        auctionAtEighty();
        when(listings.gameKickoff(conn, GAME)).thenReturn(NOW);

        assertSame(BidRejection.AUCTION_ENDED, bid("85.00").rejection());
        verify(bids, never()).save(any(), any());
    }

    @Test
    void unverifiedAccountCannotBidOrClaimASeatByBidding() throws SQLException {
        auctionAtEighty();
        when(users.isVerified(conn, BIDDER)).thenReturn(false);

        assertSame(BidRejection.UNVERIFIED, bid("85.00").rejection());
        verify(rooms, never()).joinLocked(any(), anyInt(), anyInt());
        verify(bids, never()).save(any(), any());
    }

    @Test
    @DisplayName("a bid with plenty of time left changes the end time not at all")
    void earlyBidDoesNotExtend() throws SQLException {
        Instant endTime = NOW.plus(Duration.ofHours(1));
        when(listings.findForUpdate(conn, LISTING)).thenReturn(
            Optional.of(listing("80.00", 9, endTime, ListingStatus.ACTIVE)));

        BidResult result = bid("85.00");

        assertFalse(result.endTimeExtended());
        assertEquals(endTime, result.endTime());
    }

    @Test
    @DisplayName("the end time only ever moves later")
    void extensionNeverShortensAnAuction() {
        Instant farFuture = NOW.plus(Duration.ofDays(1));
        assertEquals(farFuture, BidService.extendedEndTime(farFuture, NOW));

        Instant soon = NOW.plus(Duration.ofSeconds(5));
        assertEquals(NOW.plus(BidService.ANTI_SNIPE_WINDOW),
            BidService.extendedEndTime(soon, NOW));

        assertTrue(BidService.wouldExtend(soon, NOW));
        assertFalse(BidService.wouldExtend(farFuture, NOW));
    }

    @Test
    @DisplayName("a bid exactly on the window boundary does not extend")
    void boundaryDoesNotExtend() {
        Instant exactly = NOW.plus(BidService.ANTI_SNIPE_WINDOW);
        // "less than three minutes left" extends; exactly three minutes is not less.
        assertFalse(BidService.wouldExtend(exactly, NOW));
        assertEquals(exactly, BidService.extendedEndTime(exactly, NOW));
    }

    // ---------------------------------------------------------------- rejections

    @Test
    @DisplayName("a bid at or below the current price is refused and nothing is written")
    void tooLowIsRefused() throws SQLException {
        auctionAtEighty();

        assertSame(BidRejection.TOO_LOW, bid("80.00").rejection(), "matching is not beating");
        assertSame(BidRejection.TOO_LOW, bid("79.99").rejection());

        // From the testing plan: a refused bid must not touch the leader, the price or the clock.
        verify(listings, never()).applyBid(any(), anyInt(), anyInt(), any(), any());
        verify(bids, never()).save(any(), any());
        verify(notifier, never()).outbid(any(), anyInt(), anyInt(), any());
    }

    @Test
    @DisplayName("a bid on an auction whose clock has run out is refused")
    void endedAuctionIsRefused() throws SQLException {
        // Still ACTIVE in the database because the closer job has not caught up yet. The bid
        // must still be refused: the auction is over in every sense that matters.
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("80.00", 9, NOW.minus(Duration.ofSeconds(1)), ListingStatus.ACTIVE)));

        assertSame(BidRejection.AUCTION_ENDED, bid("85.00").rejection());
        verify(listings, never()).applyBid(any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("a bid on an auction already closed is refused")
    void closedAuctionIsRefused() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("80.00", 9, NOW.plus(Duration.ofHours(1)), ListingStatus.SOLD)));

        assertSame(BidRejection.AUCTION_CLOSED, bid("85.00").rejection());
    }

    @Test
    @DisplayName("a listing that does not exist is refused, not a crash")
    void missingListingIsRefused() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.empty());

        assertSame(BidRejection.NO_SUCH_LISTING, bid("85.00").rejection());
    }

    @Test
    @DisplayName("a seller cannot bid on their own listing")
    void sellerCannotBidOnOwnListing() throws SQLException {
        auctionAtEighty();

        BidResult result = service.placeBidLocked(conn, SELLER, LISTING, new BigDecimal("85.00"));

        assertSame(BidRejection.OWN_LISTING, result.rejection());
        verify(listings, never()).applyBid(any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("the current leader cannot bid against themselves")
    void leaderCannotOutbidThemselves() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(
            listing("80.00", BIDDER, NOW.plus(Duration.ofHours(1)), ListingStatus.ACTIVE)));

        assertSame(BidRejection.ALREADY_WINNING, bid("90.00").rejection());
    }

    @Test
    @DisplayName("a bid larger than the balance is refused")
    void insufficientBalanceIsRefused() throws SQLException {
        auctionAtEighty();
        when(balances.findForUpdate(conn, BIDDER)).thenReturn(Optional.of(new BigDecimal("60.00")));

        // From the testing plan: carol bids 50 with a 60 dollar balance passes; 85 does not.
        assertSame(BidRejection.INSUFFICIENT_BALANCE, bid("85.00").rejection());
        verify(listings, never()).applyBid(any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("a bidder with no balance row at all is refused rather than treated as rich")
    void missingBalanceIsRefused() throws SQLException {
        auctionAtEighty();
        when(balances.findForUpdate(conn, BIDDER)).thenReturn(Optional.empty());

        assertSame(BidRejection.INSUFFICIENT_BALANCE, bid("85.00").rejection());
    }

    @Test
    @DisplayName("a bidder in the waiting queue cannot bid")
    void queuedBidderIsRefused() throws SQLException {
        auctionAtEighty();
        when(rooms.joinLocked(conn, LISTING, BIDDER)).thenReturn(AuctionSeat.waiting(3, 12));

        assertSame(BidRejection.NOT_ADMITTED, bid("85.00").rejection());
        verify(listings, never()).applyBid(any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    @DisplayName("one ticket per game: a bidder who already owns one is refused")
    void bidderWhoAlreadyHasATicketIsRefused() throws SQLException {
        auctionAtEighty();
        when(tickets.countOwnedForGame(conn, BIDDER, GAME)).thenReturn(1L);

        assertSame(BidRejection.ALREADY_HAS_TICKET, bid("85.00").rejection());
    }

    @Test
    void bidderCannotSpendFundsHeldByAnotherWinningBid() throws SQLException {
        auctionAtEighty();
        when(balances.findForUpdate(conn, BIDDER)).thenReturn(Optional.of(new BigDecimal("100.00")));
        when(balances.heldForWinningBids(conn, BIDDER)).thenReturn(new BigDecimal("80.00"));

        assertSame(BidRejection.INSUFFICIENT_BALANCE, bid("85.00").rejection());
        verify(bids, never()).save(any(), any());
    }

    @Test
    void bidderCannotLeadTwoAuctionsForTheSameGame() throws SQLException {
        auctionAtEighty();
        when(listings.hasWinningBidForGame(conn, BIDDER, GAME)).thenReturn(true);

        assertSame(BidRejection.ALREADY_LEADS_FOR_GAME, bid("85.00").rejection());
        verify(bids, never()).save(any(), any());
    }

    @Test
    @DisplayName("amounts that are not money are refused before any lookup")
    void invalidAmountsAreRefusedUpFront() throws SQLException {
        // placeBid, not placeBidLocked: these never reach the database at all.
        assertSame(BidRejection.INVALID_AMOUNT,
            service.placeBid(BIDDER, LISTING, new BigDecimal("-5.00")).rejection());
        assertSame(BidRejection.INVALID_AMOUNT,
            service.placeBid(BIDDER, LISTING, BigDecimal.ZERO).rejection());
        assertSame(BidRejection.INVALID_AMOUNT,
            service.placeBid(BIDDER, LISTING, new BigDecimal("55.555")).rejection(),
            "fractions of a cent");
        assertSame(BidRejection.INVALID_AMOUNT,
            service.placeBid(BIDDER, LISTING, null).rejection());
        assertSame(BidRejection.INVALID_AMOUNT,
            service.placeBid(BIDDER, LISTING, new BigDecimal("100000.00")).rejection(),
            "over the price cap");

        verify(listings, never()).findForUpdate(any(), anyInt());
    }

    @Test
    @DisplayName("losing the race at the UPDATE is reported as too low, not as a success")
    void lostRaceAtUpdateIsRefused() throws SQLException {
        auctionAtEighty();
        // The guards on the UPDATE itself matched nothing, which is what a lost race looks like
        // if a caller ever runs without the row lock.
        when(listings.applyBid(any(), anyInt(), anyInt(), any(), any())).thenReturn(0);

        BidResult result = bid("85.00");

        assertFalse(result.accepted());
        assertSame(BidRejection.TOO_LOW, result.rejection());
        verify(bids, never()).save(any(), any());
    }

    @Test
    @DisplayName("the bid row carries the bidder, the amount and the time it was placed")
    void savedBidMatchesWhatWasPlaced() throws SQLException {
        auctionAtEighty();

        bid("85.00");

        org.mockito.ArgumentCaptor<Bid> saved = org.mockito.ArgumentCaptor.forClass(Bid.class);
        verify(bids).save(eq(conn), saved.capture());
        assertEquals(BIDDER, saved.getValue().getBidderId());
        assertEquals(LISTING, saved.getValue().getListingId());
        assertEquals(new BigDecimal("85.00"), saved.getValue().getAmount());
        assertEquals(NOW, saved.getValue().getCreatedAt());
    }
}
