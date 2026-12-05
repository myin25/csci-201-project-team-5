package edu.usc.team5.service;

import edu.usc.team5.dao.AuctionParticipantDAO;
import edu.usc.team5.dao.AuctionQueueDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.AuctionQueueEntry;
import edu.usc.team5.model.AuctionSeat;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.QueueStatus;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;
import edu.usc.team5.util.Validator;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Who is allowed to bid in an auction, and who is waiting for a turn.
 *
 * The high-level requirements cap an auction at 100 bidders ("scoped to 100 users per bid for
 * rate limiting"). Bidder number 101 is not turned away: they are parked in a waiting queue,
 * told their place in line, and let in automatically when a seat frees up. Watching an auction
 * is never capped. Anyone, including guests, can have the page open and see the price move;
 * only bidding needs a seat.
 *
 * <p><b>How the cap is actually enforced.</b> Counting seats and then inserting one is two
 * statements, and 101 people arriving at once would all count 99 and all insert. So every
 * method that changes seats first locks the auction's Listings row with
 * {@link ListingDAO#findForUpdate}. The database then runs those arrivals one at a time, each
 * seeing the seats the one before it took. The same lock is what {@link BidService} takes, so a
 * join and a bid on one auction can never interleave either.
 *
 * <p><b>Why seats are given up.</b> A browser that closes keeps its row until something removes
 * it, and a seat held by a closed laptop is a seat the next person in line never gets. The
 * browser sends a heartbeat every {@link #HEARTBEAT_SECONDS} seconds;
 * {@link #sweepIdleSeats()} frees anything that has gone quiet for {@link #IDLE_TIMEOUT} and
 * admits whoever is next.
 */
public class AuctionRoomService {

    private static final Logger LOG = Logger.getLogger(AuctionRoomService.class.getName());

    /** Most bidders one auction holds at a time. The 101st arrival goes into the queue. */
    public static final int MAX_PARTICIPANTS = 100;

    /** How often the browser should say it is still there. */
    public static final int HEARTBEAT_SECONDS = 20;

    /**
     * A seat goes idle after three missed heartbeats. Long enough to survive a phone switching
     * from wifi to cellular, short enough that a queued bidder is not stuck behind someone who
     * walked away.
     */
    public static final Duration IDLE_TIMEOUT = Duration.ofSeconds(HEARTBEAT_SECONDS * 3L);

    /** How many idle seats one sweep clears, so a sweep cannot hold locks for long. */
    private static final int SWEEP_BATCH = 200;

    private final ListingDAO listings;
    private final AuctionParticipantDAO participants;
    private final AuctionQueueDAO queue;
    private final AuctionNotifier notifier;
    private final UserDAO users = new UserDAO();

    public AuctionRoomService() {
        this(new ListingDAO(), new AuctionParticipantDAO(), new AuctionQueueDAO(),
            NotificationService.getInstance());
    }

    public AuctionRoomService(ListingDAO listings, AuctionParticipantDAO participants,
                              AuctionQueueDAO queue, AuctionNotifier notifier) {
        this.listings = listings;
        this.participants = participants;
        this.queue = queue;
        this.notifier = notifier;
    }

    /**
     * One user let into an auction because a seat opened up. Returned so the caller can push
     * them a WebSocket message telling them they can bid now.
     *
     * @param listingId the auction
     * @param userId    who was admitted
     */
    public record Admission(int listingId, int userId) {}

    /**
     * Claims a bidding seat, or joins the waiting queue if the auction is already full.
     *
     * @return whether the user is admitted, and where they are in line if not
     * @throws ApiException 404 if there is no such listing, 409 if the auction is not running
     */
    public AuctionSeat join(int listingId, int userId) throws SQLException {
        return Db.inTransaction(conn -> {
            Listing listing = lockRunningAuction(conn, listingId);
            if (!Validator.isValidQuantity(listing.getQuantity()) || listing.getSellerId() == userId
                    || !users.isVerified(conn, userId)) {
                return AuctionSeat.waiting(0, 0);
            }
            return joinLocked(conn, listing.getListingId(), userId);
        });
    }

    /**
     * Gives up a seat, and lets the next person in line take it.
     *
     * An explicit leave applies to the account. Closing a tab leaves the shared seat in place
     * until heartbeats from all tabs stop.
     *
     * @return the user who moved up into the free seat, if there was one waiting
     */
    public Optional<Admission> leave(int listingId, int userId) throws SQLException {
        return Db.inTransaction(conn -> {
            Optional<Listing> listing = listings.findForUpdate(conn, listingId);
            if (listing.isEmpty() || !isOpen(conn, listing.get())) {
                return Optional.empty();
            }
            return leaveLocked(conn, listingId, userId);
        });
    }

    /**
     * Where this user stands without changing anything: admitted, or queued at this position.
     * Used when a page loads so it can render the right controls before anyone clicks.
     */
    public AuctionSeat seatFor(int listingId, int userId) throws SQLException {
        try (Connection conn = listingsConnection()) {
            if (participants.isParticipant(conn, listingId, userId)) {
                return AuctionSeat.admitted((int) queue.countWaiting(conn, listingId));
            }
            Optional<AuctionQueueEntry> entry = queue.find(conn, listingId, userId);
            int queueLength = (int) queue.countWaiting(conn, listingId);
            if (entry.isPresent() && entry.get().isWaiting()) {
                int place = (int) queue.placeInLine(conn, listingId, entry.get().position());
                return AuctionSeat.waiting(place, queueLength);
            }
            return AuctionSeat.waiting(0, queueLength);
        }
    }

    /** Records that a browser is still on the page, so the sweeper leaves its seat alone. */
    public void heartbeat(int listingId, int userId) throws SQLException {
        Instant now = Clock.now();
        queue.touchWaiting(listingId, userId, now);
        participants.touch(listingId, userId, now);
    }

    /**
     * Frees every seat whose browser has gone quiet and admits whoever was waiting behind it.
     * Run on a timer by {@link edu.usc.team5.scheduler.AuctionJobs}.
     *
     * @return everyone who was let in, so the caller can tell them over their WebSocket
     */
    public List<Admission> sweepIdleSeats() throws SQLException {
        Instant cutoff = Clock.now().minus(IDLE_TIMEOUT);
        for (int listingId : queue.findListingsWithIdleWaiters(cutoff, SWEEP_BATCH)) {
            try {
                Db.inTransaction(conn -> {
                    listings.findForUpdate(conn, listingId);
                    return queue.expireWaiting(conn, listingId, cutoff);
                });
            } catch (SQLException | RuntimeException e) {
                LOG.log(Level.WARNING, "Could not clear idle waiters: listing " + listingId, e);
            }
        }
        List<int[]> idle = participants.findIdle(cutoff, SWEEP_BATCH);
        List<Admission> admitted = new ArrayList<>();
        for (int[] pair : idle) {
            try {
                Db.inTransaction(conn -> {
                    listings.findForUpdate(conn, pair[0]);
                    return expireSeatLocked(conn, pair[0], pair[1], cutoff);
                }).ifPresent(admitted::add);
            } catch (SQLException | RuntimeException e) {
                // One seat that cannot be freed must not stop the rest of the sweep.
                LOG.log(Level.WARNING, "Could not free idle seat: listing " + pair[0]
                    + ", user " + pair[1], e);
            }
        }
        return admitted;
    }

    /**
     * Clears the seats and the queue of an auction that has closed. Runs inside the closing
     * transaction, so the seats disappear in the same commit that ends the auction.
     */
    public void closeRoom(Connection conn, int listingId) throws SQLException {
        participants.removeAll(conn, listingId);
        queue.clearWaiting(conn, listingId);
    }

    /** Read under the listing lock before clearing the room. */
    Set<Integer> currentParticipantIds(Connection conn, int listingId) throws SQLException {
        Set<Integer> users = new LinkedHashSet<>(participants.findUserIds(conn, listingId));
        users.addAll(queue.findWaitingUserIds(conn, listingId));
        return users;
    }

    // ------------------------------------------------------------- inside an open transaction

    /**
     * The seat logic itself, for a caller that already holds the listing lock. {@link BidService}
     * uses this so that a bid from someone who has not joined yet (a reconnected browser, or a
     * bid posted straight to the API) still gets a seat if one is free, rather than being
     * rejected for a technicality.
     */
    AuctionSeat joinLocked(Connection conn, int listingId, int userId) throws SQLException {
        int queueLength = (int) queue.countWaiting(conn, listingId);
        if (participants.isParticipant(conn, listingId, userId)) {
            participants.touch(conn, listingId, userId, Clock.now());
            return AuctionSeat.admitted(queueLength);
        }

        long taken = participants.count(conn, listingId);
        boolean queueEmpty = queueLength == 0;
        // Someone already waiting must not be jumped by a new arrival, even if a seat is free:
        // the sweeper or a leave will admit them in order.
        if (taken < MAX_PARTICIPANTS && queueEmpty) {
            participants.add(conn, listingId, userId, Clock.now());
            queue.setStatus(conn, listingId, userId, QueueStatus.ADMITTED);
            return AuctionSeat.admitted(0);
        }

        AuctionQueueEntry entry = queue.enqueue(conn, listingId, userId, Clock.now());
        int place = (int) queue.placeInLine(conn, listingId, entry.position());
        return AuctionSeat.waiting(place, (int) queue.countWaiting(conn, listingId));
    }

    /** {@link #leave} for a caller that already holds the listing lock. */
    Optional<Admission> leaveLocked(Connection conn, int listingId, int userId)
            throws SQLException {
        int removed = participants.remove(conn, listingId, userId);
        queue.setStatus(conn, listingId, userId, QueueStatus.LEFT);
        if (removed == 0) {
            return Optional.empty();
        }
        return admitNext(conn, listingId);
    }

    Optional<Admission> expireSeatLocked(Connection conn, int listingId, int userId, Instant cutoff)
            throws SQLException {
        if (participants.removeIfIdle(conn, listingId, userId, cutoff) == 0) {
            return Optional.empty();
        }
        queue.setStatus(conn, listingId, userId, QueueStatus.LEFT);
        return admitNext(conn, listingId);
    }

    /**
     * Moves the person at the front of the queue into a free seat. Does nothing if nobody is
     * waiting or if the auction is somehow full again.
     */
    private Optional<Admission> admitNext(Connection conn, int listingId) throws SQLException {
        Optional<Listing> listing = listings.findForUpdate(conn, listingId);
        if (listing.isEmpty() || !isOpen(conn, listing.get())
                || !Validator.isValidQuantity(listing.get().getQuantity())) {
            return Optional.empty();
        }
        if (participants.count(conn, listingId) >= MAX_PARTICIPANTS) {
            return Optional.empty();
        }
        queue.expireWaiting(conn, listingId, Clock.now().minus(IDLE_TIMEOUT));
        Optional<AuctionQueueEntry> next = queue.findNextWaiting(conn, listingId);
        if (next.isEmpty()) {
            return Optional.empty();
        }
        int nextUserId = next.get().userId();
        participants.add(conn, listingId, nextUserId, Clock.now());
        queue.setStatus(conn, listingId, nextUserId, QueueStatus.ADMITTED);
        notifier.queueAdmitted(conn, nextUserId, listingId);
        return Optional.of(new Admission(listingId, nextUserId));
    }

    /**
     * Locks the auction and checks it is still running. Shared with {@link BidService} through
     * this package, so there is one definition of "this auction is open for business".
     */
    Listing lockRunningAuction(Connection conn, int listingId) throws SQLException {
        Listing listing = listings.findForUpdate(conn, listingId)
            .orElseThrow(() -> new ApiException(404, "That listing no longer exists"));
        if (!isOpen(conn, listing)) {
            throw new ApiException(409, "This auction has already closed");
        }
        return listing;
    }

    private boolean isOpen(Connection conn, Listing listing) throws SQLException {
        return listing.isActive() && Clock.now().isBefore(listings.gameKickoff(conn, listing.getGameId()));
    }

    private Connection listingsConnection() throws SQLException {
        return Db.getConnection();
    }
}
