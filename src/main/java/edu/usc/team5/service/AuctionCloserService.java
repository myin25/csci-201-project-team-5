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
import edu.usc.team5.util.Db;
import edu.usc.team5.util.Validator;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Ending an auction: paying the seller, handing over the tickets, and telling everyone.
 *
 * <p>Auctions end on a clock, not on a click, so something has to notice that the clock ran
 * out. {@link #closeDueAuctions()} is that something, run every few seconds by
 * {@link edu.usc.team5.scheduler.AuctionJobs}. It finds listings that are still ACTIVE with an
 * end time in the past and settles each one.
 *
 * <p><b>Settlement.</b> No bids: the tickets go back to the seller and the listing is
 * EXPIRED. Bids and the winner can pay: money moves from winner to seller, the tickets change
 * hands, the listing is SOLD and the Transaction is COMPLETED. Bids but the winner cannot pay
 * (they spent the balance winning something else while this auction ran): the Transaction is
 * FAILED, the tickets stay with the seller, and the listing is EXPIRED. Older bids can
 * still reach this path. If the highest bidder already owns a ticket for the game, the
 * listing expires and the buyer is never charged.
 *
 * <p><b>Safe to run twice.</b> The scheduler runs on a timer, and more than one Tomcat could
 * run it at once. Each close locks its listing and then re-checks that the listing is still
 * ACTIVE; the second attempt finds it is not and returns
 * {@link AuctionOutcome.Ending#SKIPPED} without touching anything. The UNIQUE constraint on
 * {@code Transactions.listing_id} is the backstop under that: a second settlement cannot insert
 * a second sale even if the status check were somehow bypassed.
 *
 * <p><b>All or nothing.</b> Every close runs in one transaction, so there is no moment where
 * the buyer has been charged but the seller has not been paid, or where the tickets moved but
 * the listing still looks open. If anything throws, the whole settlement rolls back and the
 * next sweep tries again.
 *
 * <p>This class deliberately knows nothing about WebSockets. It returns what happened, and the
 * scheduler pushes that to the browsers. That keeps closing testable without a servlet
 * container.
 */
public class AuctionCloserService {

    private static final Logger LOG = Logger.getLogger(AuctionCloserService.class.getName());

    /** How many auctions one sweep settles, so a backlog cannot hold locks for minutes. */
    private static final int BATCH_SIZE = 100;

    /**
     * How long a listing that failed to close waits before the next attempt. A listing whose
     * ticket row is missing fails on purpose and stays ACTIVE until someone repairs the data;
     * without a pause it would be retried, and logged as SEVERE, on every two-second sweep.
     */
    static final Duration RETRY_DELAY = Duration.ofMinutes(1);

    /** Listing id to the earliest time it may be tried again. Cleared when it closes. */
    private final Map<Integer, Instant> retryAfter = new ConcurrentHashMap<>();

    private final ListingDAO listings;
    private final BidDAO bids;
    private final BalanceDAO balances;
    private final TicketDAO tickets;
    private final TransactionDAO transactions;
    private final AuctionRoomService rooms;
    private final AuctionNotifier notifier;

    public AuctionCloserService() {
        this(new ListingDAO(), new BidDAO(), new BalanceDAO(), new TicketDAO(),
            new TransactionDAO(), new AuctionRoomService(), NotificationService.getInstance());
    }

    public AuctionCloserService(ListingDAO listings, BidDAO bids, BalanceDAO balances,
                                TicketDAO tickets, TransactionDAO transactions,
                                AuctionRoomService rooms, AuctionNotifier notifier) {
        this.listings = listings;
        this.bids = bids;
        this.balances = balances;
        this.tickets = tickets;
        this.transactions = transactions;
        this.rooms = rooms;
        this.notifier = notifier;
    }

    /**
     * Settles every auction whose end time has passed.
     *
     * Each auction is its own transaction, so one listing with a problem cannot stop the rest
     * from closing.
     *
     * @return what happened to each, SKIPPED entries left out
     */
    public List<AuctionOutcome> closeDueAuctions() throws SQLException {
        List<Integer> due = listings.findDueForClosing(Clock.now(), BATCH_SIZE);
        List<AuctionOutcome> outcomes = new ArrayList<>(due.size());
        for (int listingId : due) {
            Instant waitUntil = retryAfter.get(listingId);
            if (waitUntil != null && Clock.now().isBefore(waitUntil)) {
                continue;
            }
            try {
                AuctionOutcome outcome = closeListing(listingId);
                retryAfter.remove(listingId);
                if (outcome.ending() != AuctionOutcome.Ending.SKIPPED) {
                    outcomes.add(outcome);
                }
            } catch (SQLException | RuntimeException e) {
                // Log and move on. Without this, a listing that keeps failing would come up
                // first on every sweep (they are ordered by end time) and block every auction
                // behind it from ever closing. The pause keeps it from flooding the log.
                retryAfter.put(listingId, Clock.now().plus(RETRY_DELAY));
                LOG.log(Level.SEVERE, "Could not close listing " + listingId + "; will retry in "
                    + RETRY_DELAY.toSeconds() + " seconds", e);
            }
        }
        return outcomes;
    }

    /**
     * Settles one auction.
     *
     * @return what happened, or {@link AuctionOutcome.Ending#SKIPPED} if the listing was
     *         already closed or has not reached its end time
     */
    public AuctionOutcome closeListing(int listingId) throws SQLException {
        return Db.inTransactionRetrying(conn -> closeLocked(conn, listingId));
    }

    /**
     * The settlement itself, inside the transaction. Package-private so a test can run it
     * against mock DAOs on one connection, without a database or a servlet container.
     */
    AuctionOutcome closeLocked(Connection conn, int listingId) throws SQLException {
        Optional<Listing> found = listings.findForUpdate(conn, listingId);
        if (found.isEmpty()) {
            return AuctionOutcome.skipped(listingId);
        }
        Listing listing = found.get();

        // Already settled by another sweep, or cancelled by an admin.
        if (!listing.getStatus().acceptsBids()) {
            return AuctionOutcome.skipped(listingId);
        }
        // Still running. This happens when a last-second bid extended the end time between the
        // sweep picking this listing up and the lock being granted, which is exactly the case
        // the anti-snipe rule is for: the auction must not close early.
        if (Clock.now().isBefore(listing.getEndTime())) {
            return AuctionOutcome.skipped(listingId);
        }

        AuctionOutcome outcome;
        if (!Validator.isValidQuantity(listing.getQuantity())) {
            outcome = expireUnsold(conn, listing);
            for (int bidderId : bids.findOtherBidderIds(conn, listingId, null)) {
                notifier.bundleExpired(conn, bidderId, listingId);
            }
        } else {
            outcome = listing.hasBids() ? settleSale(conn, listing) : expireUnsold(conn, listing);
        }
        rooms.closeRoom(conn, listingId);
        return outcome;
    }

    /** The auction ended without a sale, so the tickets go back to the seller. */
    private AuctionOutcome expireUnsold(Connection conn, Listing listing) throws SQLException {
        listings.finish(conn, listing.getListingId(), ListingStatus.EXPIRED);
        tickets.returnToSeller(conn, listing.getListingId(), listing.getSellerId());
        notifier.expired(conn, listing.getSellerId(), listing.getListingId());
        return AuctionOutcome.expired(listing.getListingId(), listing.getSellerId());
    }

    /**
     * There was a winner. Charge them, pay the seller, move the tickets.
     *
     * The pending transaction, balance changes and ticket transfer commit together.
     */
    private AuctionOutcome settleSale(Connection conn, Listing listing) throws SQLException {
        int listingId = listing.getListingId();
        int sellerId = listing.getSellerId();
        int winnerId = listing.getHighestBidderId();
        BigDecimal price = listing.getCurrentPrice();
        Instant now = Clock.now();

        // Serialize ownership checks across auctions. Lock both accounts in ID order so
        // simultaneous sales between the same two users take the locks in the same order.
        balances.findForUpdate(conn, Math.min(winnerId, sellerId));
        balances.findForUpdate(conn, Math.max(winnerId, sellerId));
        if (tickets.countOwnedForGame(conn, winnerId, listing.getGameId()) > 0) {
            listings.finish(conn, listingId, ListingStatus.EXPIRED);
            tickets.returnToSeller(conn, listingId, sellerId);
            notifier.duplicateTicket(conn, winnerId, listingId);
            notifier.expired(conn, sellerId, listingId);
            return AuctionOutcome.duplicateTicket(listingId, sellerId);
        }

        long transactionId = transactions.create(conn, listingId, winnerId, sellerId, price,
            PaymentStatus.PENDING, now);

        // One conditional UPDATE: the database checks the balance and takes the money in the
        // same statement, so a balance that was spent a moment ago cannot slip through.
        boolean paid = balances.debitIfSufficient(conn, winnerId, price);

        if (!paid) {
            transactions.updateStatus(conn, transactionId, PaymentStatus.FAILED);
            listings.finish(conn, listingId, ListingStatus.EXPIRED);
            tickets.returnToSeller(conn, listingId, sellerId);
            notifier.paymentFailed(conn, winnerId, listingId, price);
            notifier.expired(conn, sellerId, listingId);
            notifyLosers(conn, listingId, winnerId);
            return AuctionOutcome.paymentFailed(listingId, winnerId, sellerId, price);
        }

        int transferred = tickets.transferListedTicket(conn, listingId, sellerId, winnerId);
        if (transferred != 1) {
            throw new SQLException("Expected one listed ticket for auction " + listingId
                + ", transferred " + transferred);
        }
        balances.credit(conn, sellerId, price);
        transactions.updateStatus(conn, transactionId, PaymentStatus.COMPLETED);
        listings.finish(conn, listingId, ListingStatus.SOLD);

        notifier.won(conn, winnerId, listingId, price);
        notifier.sold(conn, sellerId, listingId, price);
        notifyLosers(conn, listingId, winnerId);

        return AuctionOutcome.sold(listingId, winnerId, sellerId, price);
    }

    /** Tells everyone who bid and did not win. The winner is excluded; they get WON instead. */
    private void notifyLosers(Connection conn, int listingId, Integer winnerId)
            throws SQLException {
        for (int userId : bids.findOtherBidderIds(conn, listingId, winnerId)) {
            notifier.lostAuction(conn, userId, listingId);
        }
    }
}
