package edu.usc.team5.service;

import edu.usc.team5.dao.AuctionParticipantDAO;
import edu.usc.team5.dao.AuctionQueueDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.model.AuctionQueueEntry;
import edu.usc.team5.model.AuctionSeat;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.model.QueueStatus;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The 100-bidder cap and the waiting queue behind it.
 *
 * The cap is the kind of rule that looks obviously right and is easy to get wrong at the edge,
 * so the boundary itself is tested: bidder 100 gets in, bidder 101 does not. The other tests
 * cover the two ways the queue can go wrong, both of which would be invisible in casual use:
 * someone new taking a seat ahead of a person already waiting, and a freed seat going to nobody.
 */
class AuctionRoomServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T18:00:00Z");
    private static final int LISTING = 1;
    private static final int USER = 42;

    private ListingDAO listings;
    private AuctionParticipantDAO participants;
    private AuctionQueueDAO queue;
    private AuctionNotifier notifier;
    private Connection conn;
    private AuctionRoomService rooms;

    @BeforeEach
    void setUp() throws SQLException {
        Clock.setFixed(NOW);

        listings = mock(ListingDAO.class);
        participants = mock(AuctionParticipantDAO.class);
        queue = mock(AuctionQueueDAO.class);
        notifier = mock(AuctionNotifier.class);
        conn = mock(Connection.class);
        rooms = new AuctionRoomService(listings, participants, queue, notifier);

        when(participants.isParticipant(any(), anyInt(), anyInt())).thenReturn(false);
        when(queue.countWaiting(any(), anyInt())).thenReturn(0L);
        when(queue.findNextWaiting(any(), anyInt())).thenReturn(Optional.empty());
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(listingEndingAt(NOW.plusSeconds(60))));
        when(listings.gameKickoff(conn, 3)).thenReturn(NOW.plusSeconds(120));
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    private static AuctionQueueEntry waiting(int userId, int position) {
        return new AuctionQueueEntry(position, LISTING, userId, position, NOW,
            QueueStatus.WAITING);
    }

    private static Listing listingEndingAt(Instant end) {
        return new Listing(LISTING, 7, 3, "12", "4", 1, BigDecimal.TEN, BigDecimal.TEN,
            null, NOW.minusSeconds(300), end, ListingStatus.ACTIVE);
    }

    @Test
    void expiredAuctionRejectsJoinsAndDoesNotPromoteTheQueue() throws SQLException {
        when(listings.findForUpdate(conn, LISTING)).thenReturn(Optional.of(listingEndingAt(NOW)));
        when(participants.remove(conn, LISTING, USER)).thenReturn(1);

        assertEquals(409, assertThrows(ApiException.class,
            () -> rooms.lockRunningAuction(conn, LISTING)).getStatus());
        assertTrue(rooms.leaveLocked(conn, LISTING, USER).isEmpty());
        verify(queue, never()).findNextWaiting(any(), anyInt());
    }

    @Test
    void kickoffBlocksAdmissionEvenIfAnOlderListingHasALaterDeadline() throws SQLException {
        when(listings.gameKickoff(conn, 3)).thenReturn(NOW);

        assertEquals(409, assertThrows(ApiException.class,
            () -> rooms.lockRunningAuction(conn, LISTING)).getStatus());
    }

    // ---------------------------------------------------------------- the cap

    @Test
    @DisplayName("a bidder gets a seat while the auction has room")
    void bidderGetsASeat() throws SQLException {
        when(participants.count(conn, LISTING)).thenReturn(5L);

        AuctionSeat seat = rooms.joinLocked(conn, LISTING, USER);

        assertTrue(seat.admitted());
        assertEquals(0, seat.position());
        verify(participants).add(conn, LISTING, USER, NOW);
    }

    @Test
    @DisplayName("bidder 100 is the last one in")
    void hundredthBidderGetsTheLastSeat() throws SQLException {
        when(participants.count(conn, LISTING))
            .thenReturn((long) AuctionRoomService.MAX_PARTICIPANTS - 1);

        assertTrue(rooms.joinLocked(conn, LISTING, USER).admitted());
        verify(participants).add(conn, LISTING, USER, NOW);
    }

    @Test
    @DisplayName("bidder 101 waits in the queue and is told their place")
    void hundredAndFirstBidderWaits() throws SQLException {
        when(participants.count(conn, LISTING))
            .thenReturn((long) AuctionRoomService.MAX_PARTICIPANTS);
        when(queue.enqueue(conn, LISTING, USER, NOW)).thenReturn(waiting(USER, 1));
        when(queue.placeInLine(conn, LISTING, 1)).thenReturn(1L);
        when(queue.countWaiting(conn, LISTING)).thenReturn(0L, 1L);

        AuctionSeat seat = rooms.joinLocked(conn, LISTING, USER);

        assertFalse(seat.admitted());
        assertEquals(1, seat.position(), "first in line");
        verify(participants, never()).add(any(), anyInt(), anyInt(), any());
    }

    @Test
    @DisplayName("someone who already has a seat keeps it instead of taking a second one")
    void rejoiningDoesNotTakeASecondSeat() throws SQLException {
        // A browser whose socket dropped and reconnected lands here.
        when(participants.isParticipant(conn, LISTING, USER)).thenReturn(true);

        assertTrue(rooms.joinLocked(conn, LISTING, USER).admitted());
        verify(participants, never()).add(any(), anyInt(), anyInt(), any());
    }

    @Test
    @DisplayName("a new arrival does not jump someone already waiting, even when a seat is free")
    void newArrivalDoesNotJumpTheQueue() throws SQLException {
        // A seat opened up but 12 people are already in line. Handing it to whoever happens to
        // load the page next would quietly make the queue meaningless.
        when(participants.count(conn, LISTING)).thenReturn(50L);
        when(queue.countWaiting(conn, LISTING)).thenReturn(12L);
        when(queue.enqueue(conn, LISTING, USER, NOW)).thenReturn(waiting(USER, 13));
        when(queue.placeInLine(conn, LISTING, 13)).thenReturn(13L);

        AuctionSeat seat = rooms.joinLocked(conn, LISTING, USER);

        assertFalse(seat.admitted());
        assertEquals(13, seat.position());
        verify(participants, never()).add(any(), anyInt(), anyInt(), any());
    }

    // ---------------------------------------------------------------- giving a seat up

    @Test
    @DisplayName("leaving hands the seat to the next person in line and tells them")
    void leavingAdmitsTheNextInLine() throws SQLException {
        when(participants.remove(conn, LISTING, USER)).thenReturn(1);
        when(participants.count(conn, LISTING)).thenReturn(99L);
        when(queue.findNextWaiting(conn, LISTING)).thenReturn(Optional.of(waiting(77, 1)));

        Optional<AuctionRoomService.Admission> admitted = rooms.leaveLocked(conn, LISTING, USER);

        assertTrue(admitted.isPresent());
        assertEquals(77, admitted.get().userId());
        verify(participants).add(conn, LISTING, 77, NOW);
        verify(queue).setStatus(conn, LISTING, 77, QueueStatus.ADMITTED);
        verify(notifier).queueAdmitted(conn, 77, LISTING);
    }

    @Test
    @DisplayName("leaving with nobody waiting just frees the seat")
    void leavingWithEmptyQueueAdmitsNobody() throws SQLException {
        when(participants.remove(conn, LISTING, USER)).thenReturn(1);
        when(participants.count(conn, LISTING)).thenReturn(4L);

        assertTrue(rooms.leaveLocked(conn, LISTING, USER).isEmpty());
        verify(notifier, never()).queueAdmitted(any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("leaving twice does not admit two people for one seat")
    void leavingTwiceAdmitsOnlyOnce() throws SQLException {
        // A browser navigating away can fire both a leave request and a socket close.
        when(participants.remove(conn, LISTING, USER)).thenReturn(0);
        when(queue.findNextWaiting(conn, LISTING)).thenReturn(Optional.of(waiting(77, 1)));

        assertTrue(rooms.leaveLocked(conn, LISTING, USER).isEmpty(),
            "no seat was freed, so nobody moves up");
        verify(participants, never()).add(any(), anyInt(), anyInt(), any());
        verify(notifier, never()).queueAdmitted(any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("closing an auction clears its seats and its queue")
    void closingClearsSeatsAndQueue() throws SQLException {
        rooms.closeRoom(conn, LISTING);

        verify(participants).removeAll(conn, LISTING);
        verify(queue).clearWaiting(conn, LISTING);
    }

    @Test
    void currentParticipantsIncludeSeatedAndWaitingUsers() throws SQLException {
        when(participants.findUserIds(conn, LISTING)).thenReturn(List.of(11, 12));
        when(queue.findWaitingUserIds(conn, LISTING)).thenReturn(List.of(12, 13));

        assertEquals(Set.of(11, 12, 13), rooms.currentParticipantIds(conn, LISTING));
    }

    @Test
    @DisplayName("the idle sweep frees abandoned seats and reports who moved up")
    void idleSweepFreesSeats() throws SQLException {
        // The sweeper uses its own transactions per seat, so what is checked here is the
        // cutoff it asks for: anything quiet for longer than the idle timeout.
        rooms.sweepIdleSeats();

        verify(participants).findIdle(NOW.minus(AuctionRoomService.IDLE_TIMEOUT), 200);
    }

    @Test
    void aFreshHeartbeatPreventsTheSweeperFromGivingTheSeatAway() throws SQLException {
        Instant cutoff = NOW.minus(AuctionRoomService.IDLE_TIMEOUT);
        when(participants.removeIfIdle(conn, LISTING, USER, cutoff)).thenReturn(0);

        assertTrue(rooms.expireSeatLocked(conn, LISTING, USER, cutoff).isEmpty());
        verify(participants, never()).remove(any(), anyInt(), anyInt());
        verify(notifier, never()).queueAdmitted(any(), anyInt(), anyInt());
    }
}
