package edu.usc.team5.service;

import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.TicketDAO;
import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.ListingRemovalService.RemovalException;
import edu.usc.team5.util.Clock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** An admin removing a listing: every step happens, on one locked row, and only once. */
class ListingRemovalServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T18:00:00Z");
    private static final int LISTING_ID = 42;
    private static final int SELLER_ID = 7;

    private final Connection conn = mock(Connection.class);
    private ListingDAO listings;
    private BidDAO bids;
    private TicketDAO tickets;
    private AuctionRoomService rooms;
    private NotificationService notifications;
    private ListingRemovalService service;

    @BeforeEach
    void setUp() throws Exception {
        Clock.setFixed(NOW);
        listings = mock(ListingDAO.class);
        bids = mock(BidDAO.class);
        tickets = mock(TicketDAO.class);
        rooms = mock(AuctionRoomService.class);
        notifications = mock(NotificationService.class);
        service = new ListingRemovalService(listings, bids, tickets, rooms, notifications);
        when(listings.gameKickoff(conn, 3)).thenReturn(NOW.plusSeconds(3600));
    }

    @AfterEach
    void resetClock() {
        Clock.reset();
    }

    private static Listing listing(ListingStatus status) {
        return new Listing(LISTING_ID, SELLER_ID, 3, "123", "18", 1,
            new BigDecimal("50.00"), new BigDecimal("85.00"), 11,
            NOW.minusSeconds(600), NOW.plusSeconds(600), status);
    }

    @Test
    void removingAnActiveListingCancelsItAndReturnsTheTickets() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(listing(ListingStatus.ACTIVE)));
        when(bids.findOtherBidderIds(conn, LISTING_ID, SELLER_ID)).thenReturn(List.of());

        AuctionOutcome outcome = service.removeLocked(conn, LISTING_ID);

        assertEquals(AuctionOutcome.Ending.CANCELLED, outcome.ending());
        assertEquals(SELLER_ID, outcome.sellerId());
        verify(listings).finish(conn, LISTING_ID, ListingStatus.CANCELLED);
        verify(tickets).returnToSeller(conn, LISTING_ID, SELLER_ID);
        verify(rooms).closeRoom(conn, LISTING_ID);
    }

    @Test
    void sellerAndEveryBidderGetListingRemoved() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(listing(ListingStatus.ACTIVE)));
        when(bids.findOtherBidderIds(conn, LISTING_ID, SELLER_ID)).thenReturn(List.of(11, 12));

        service.removeLocked(conn, LISTING_ID);

        verify(notifications).listingRemoved(conn, SELLER_ID, LISTING_ID, true);
        verify(notifications).listingRemoved(conn, 11, LISTING_ID, false);
        verify(notifications).listingRemoved(conn, 12, LISTING_ID, false);
    }

    @Test
    void removalNotifiesWaitingAndSeatedUsersBeforeClearingTheRoom() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(listing(ListingStatus.ACTIVE)));
        when(rooms.currentParticipantIds(conn, LISTING_ID)).thenReturn(Set.of(SELLER_ID, 11, 13, 14));
        when(bids.findOtherBidderIds(conn, LISTING_ID, SELLER_ID)).thenReturn(List.of(11, 12));

        service.removeLocked(conn, LISTING_ID);

        var order = inOrder(rooms);
        order.verify(rooms).currentParticipantIds(conn, LISTING_ID);
        order.verify(rooms).closeRoom(conn, LISTING_ID);
        verify(notifications).listingRemoved(conn, SELLER_ID, LISTING_ID, true);
        verify(notifications, never()).listingRemoved(conn, SELLER_ID, LISTING_ID, false);
        for (int userId : List.of(11, 12, 13, 14)) {
            verify(notifications).listingRemoved(conn, userId, LISTING_ID, false);
        }
    }

    @Test
    void elapsedDeadlineRefusesRemovalBeforeTheClosingJobRuns() throws Exception {
        var ended = new Listing(LISTING_ID, SELLER_ID, 3, "123", "18", 1,
            new BigDecimal("50.00"), new BigDecimal("85.00"), 11,
            NOW.minusSeconds(600), NOW.minusSeconds(1), ListingStatus.ACTIVE);
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(ended));

        RemovalException error = assertThrows(RemovalException.class, () -> service.removeLocked(conn, LISTING_ID));
        assertEquals(409, error.getStatus());
        verify(listings, never()).finish(conn, LISTING_ID, ListingStatus.CANCELLED);
        verify(tickets, never()).returnToSeller(conn, LISTING_ID, SELLER_ID);
    }

    @Test
    void kickoffStopsRemovalOfAnOlderListingWithALaterDeadline() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(listing(ListingStatus.ACTIVE)));
        when(listings.gameKickoff(conn, 3)).thenReturn(NOW);

        assertEquals(409, assertThrows(RemovalException.class,
            () -> service.removeLocked(conn, LISTING_ID)).getStatus());
        verify(listings, never()).finish(conn, LISTING_ID, ListingStatus.CANCELLED);
    }

    @Test
    void missingListingIs404AndChangesNothing() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.empty());

        RemovalException e = assertThrows(RemovalException.class, () -> service.removeLocked(conn, LISTING_ID));

        assertEquals(404, e.getStatus());
        verify(listings, never()).finish(conn, LISTING_ID, ListingStatus.CANCELLED);
        verify(notifications, never()).listingRemoved(conn, SELLER_ID, LISTING_ID, true);
    }

    @Test
    void endedListingIs409AndChangesNothing() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID)).thenReturn(Optional.of(listing(ListingStatus.SOLD)));

        RemovalException e = assertThrows(RemovalException.class, () -> service.removeLocked(conn, LISTING_ID));

        assertEquals(409, e.getStatus());
        verify(listings, never()).finish(conn, LISTING_ID, ListingStatus.CANCELLED);
        verify(tickets, never()).returnToSeller(conn, LISTING_ID, SELLER_ID);
        verify(notifications, never()).listingRemoved(conn, SELLER_ID, LISTING_ID, true);
    }

    @Test
    void removingTwiceOnlyNotifiesOnce() throws Exception {
        when(listings.findForUpdate(conn, LISTING_ID))
            .thenReturn(Optional.of(listing(ListingStatus.ACTIVE)))
            .thenReturn(Optional.of(listing(ListingStatus.CANCELLED)));
        when(bids.findOtherBidderIds(conn, LISTING_ID, SELLER_ID)).thenReturn(List.of(11));

        service.removeLocked(conn, LISTING_ID);
        assertThrows(RemovalException.class, () -> service.removeLocked(conn, LISTING_ID));

        verify(notifications).listingRemoved(conn, 11, LISTING_ID, false);
        verify(notifications).listingRemoved(conn, SELLER_ID, LISTING_ID, true);
    }
}
