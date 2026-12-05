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
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;
import edu.usc.team5.util.Validator;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Placing a bid: the one path that decides who is winning an auction.
 *
 * <p><b>The problem this class exists to solve.</b> Two students tap "Bid $60" in the same
 * second. Both requests arrive on different Tomcat threads. If each one reads the price, sees
 * $55, and writes $60, then both believe they won, two bids are recorded as winning, and
 * whichever write lands second decides it by accident. Worse, the first bidder is never told
 * they were outbid, because nobody noticed they were.
 *
 * <p><b>How it is solved.</b> Everything below happens inside one transaction that begins by
 * locking the auction's row with {@code SELECT ... FOR UPDATE}. The database hands that row to
 * one thread at a time, so the second thread does not read a stale price: it reads the first
 * thread's $60, finds its own $60 is no longer higher, and is rejected as TOO_LOW. One bid
 * wins, the loser gets a clear message, and the previous leader gets exactly one outbid
 * notification. Nothing is decided in Java memory, and nothing depends on which thread Tomcat
 * happened to schedule first.
 *
 * <p><b>The anti-snipe rule.</b> A bid in the last {@link #ANTI_SNIPE_WINDOW} pushes the end
 * time out to a full window from now, so the auction cannot be won by bidding one second before
 * the clock runs out: everyone watching gets a fair chance to respond. The requirements call
 * this the 3-to-5-minute rule. Three minutes is used here, which is the shortest value in that
 * range and so the one that ends auctions soonest while still satisfying it.
 *
 * <p>Leading bids hold funds until the bidder is outbid or the auction closes. The listing
 * lock protects the price. The bidder's user row lock protects commitments across auctions.
 */
public class BidService {

    /**
     * A bid landing with less than this left pushes the end time out to this much from now.
     * The high-level requirements say "highest bid wins if no other bid is set within 3-5
     * minutes"; the detailed design's algorithm writes 2 minutes. Three minutes satisfies the
     * requirement, so that is what runs. Flagged for the team in the pull request.
     */
    public static final Duration ANTI_SNIPE_WINDOW = Duration.ofMinutes(3);

    private final ListingDAO listings;
    private final BidDAO bids;
    private final BalanceDAO balances;
    private final TicketDAO tickets;
    private final AuctionRoomService rooms;
    private final AuctionNotifier notifier;
    private final UserDAO users;

    public BidService() {
        this(new ListingDAO(), new BidDAO(), new BalanceDAO(), new TicketDAO(),
            new AuctionRoomService(), NotificationService.getInstance(), new UserDAO());
    }

    public BidService(ListingDAO listings, BidDAO bids, BalanceDAO balances, TicketDAO tickets,
                      AuctionRoomService rooms, AuctionNotifier notifier, UserDAO users) {
        this.listings = listings;
        this.bids = bids;
        this.balances = balances;
        this.tickets = tickets;
        this.rooms = rooms;
        this.notifier = notifier;
        this.users = users;
    }

    /**
     * Places a bid, and says what happened.
     *
     * Never throws for an expected refusal. A bid that arrives a moment too late, or a cent too
     * low, is an ordinary outcome of a live auction, so it comes back as
     * {@code BidResult.rejected(reason)} and the caller turns that into a message. Only a real
     * database failure throws.
     *
     * @param bidderId  the logged-in user bidding
     * @param listingId the auction
     * @param amount    the bid, in dollars
     * @return accepted, with the new auction state; or rejected, with the reason
     */
    public BidResult placeBid(int bidderId, int listingId, BigDecimal amount) throws SQLException {
        // Cheap checks that need no database round trip and no lock.
        if (!Validator.isValidPrice(amount)) {
            return BidResult.rejected(BidRejection.INVALID_AMOUNT);
        }

        // Retried on deadlock: see Db.inTransactionRetrying for the lock cycle two bids can form.
        return Db.inTransactionRetrying(conn -> placeBidLocked(conn, bidderId, listingId, amount));
    }

    /**
     * The bid itself, inside the transaction. Split out so the ordering of the checks is
     * readable in one screen, and so a test can run it against one connection: package-private
     * rather than private for that reason, which lets BidServiceTest check every rejection
     * against mock DAOs without a database.
     *
     * The order matters: cheapest and most definite refusals first, so a bid on a closed
     * auction never reaches a balance query, and the row lock is held for as little time as
     * possible.
     */
    BidResult placeBidLocked(Connection conn, int bidderId, int listingId,
                                     BigDecimal amount) throws SQLException {
        Optional<Listing> found = listings.findForUpdate(conn, listingId);
        if (found.isEmpty()) {
            return BidResult.rejected(BidRejection.NO_SUCH_LISTING);
        }
        Listing listing = found.get();

        if (!listing.getStatus().acceptsBids()) {
            return BidResult.rejected(BidRejection.AUCTION_CLOSED);
        }
        if (!Validator.isValidQuantity(listing.getQuantity())) {
            return BidResult.rejected(BidRejection.INVALID_LISTING_QUANTITY);
        }

        // The row says ACTIVE but the clock has run out: the closer job has not caught up yet.
        // Rejecting here is what stops a bid landing on an auction that is over in every
        // meaningful sense.
        if (!Clock.now().isBefore(listing.getEndTime())) {
            return BidResult.rejected(BidRejection.AUCTION_ENDED);
        }

        if (listing.getSellerId() == bidderId) {
            return BidResult.rejected(BidRejection.OWN_LISTING);
        }

        if (bidderId == (listing.getHighestBidderId() == null ? -1 : listing.getHighestBidderId())) {
            return BidResult.rejected(BidRejection.ALREADY_WINNING);
        }

        // Take the user lock before reading ownership or commitments. Withdrawals and settlement
        // use the same lock, and other bids by this user cannot read the old commitments.
        Optional<BigDecimal> balance = balances.findForUpdate(conn, bidderId);
        if (balance.isEmpty()) {
            return BidResult.rejected(BidRejection.INSUFFICIENT_BALANCE);
        }
        if (!users.isVerified(conn, bidderId)) {
            return BidResult.rejected(BidRejection.UNVERIFIED);
        }
        Instant kickoff = listings.gameKickoff(conn, listing.getGameId());
        if (!Clock.now().isBefore(kickoff)) {
            return BidResult.rejected(BidRejection.AUCTION_ENDED);
        }
        if (tickets.countOwnedForGame(conn, bidderId, listing.getGameId()) > 0) {
            return BidResult.rejected(BidRejection.ALREADY_HAS_TICKET);
        }
        if (listings.hasWinningBidForGame(conn, bidderId, listing.getGameId())) {
            return BidResult.rejected(BidRejection.ALREADY_LEADS_FOR_GAME);
        }

        // The 100-bidder cap. Claiming a seat here as well as on page load means a bid posted
        // straight to the API, or from a browser whose socket dropped and reconnected, still
        // gets a seat when one is free instead of failing on a technicality.
        AuctionSeat seat = rooms.joinLocked(conn, listingId, bidderId);
        if (!seat.admitted()) {
            return BidResult.rejected(BidRejection.NOT_ADMITTED);
        }

        // The decisive comparison, against the locked row rather than against anything read
        // earlier. The first bid may equal the starting price; every later bid must beat the
        // bid it is passing, so two people cannot both win at the same number.
        if (!listing.isBidHighEnough(amount)) {
            return BidResult.rejected(BidRejection.TOO_LOW);
        }

        BigDecimal available = balance.get().subtract(balances.heldForWinningBids(conn, bidderId));
        if (available.compareTo(amount) < 0) {
            return BidResult.rejected(BidRejection.INSUFFICIENT_BALANCE);
        }

        Instant now = Clock.now();
        if (!now.isBefore(kickoff) || !now.isBefore(listing.getEndTime())) {
            return BidResult.rejected(BidRejection.AUCTION_ENDED);
        }
        Instant newEndTime = extendedEndTime(listing.getEndTime(), now);
        if (newEndTime.isAfter(kickoff)) {
            newEndTime = kickoff;
        }
        boolean extended = newEndTime.isAfter(listing.getEndTime());

        int applied = listings.applyBid(conn, listingId, bidderId, amount, newEndTime);
        if (applied == 0) {
            // The UPDATE guards repeat the checks above, so this is unreachable while the lock
            // is held. It is handled rather than ignored because a future caller that forgets
            // the lock should lose the race cleanly instead of recording a bid that did not win.
            return BidResult.rejected(BidRejection.TOO_LOW);
        }

        long bidId = bids.save(conn, Bid.forInsert(listingId, bidderId, amount, now));

        Integer outbid = listing.getHighestBidderId();
        if (outbid != null) {
            // Written in this transaction, so the previous leader is told once and only if the
            // bid itself commits.
            notifier.outbid(conn, outbid, listingId, amount);
        }

        return BidResult.accepted(bidId, listingId, bidderId, amount, newEndTime, extended,
            outbid);
    }

    /**
     * The end time after the anti-snipe rule.
     *
     * A bid with more than {@link #ANTI_SNIPE_WINDOW} left changes nothing. A bid inside the
     * window moves the end to a full window from now, so late bidding always leaves others time
     * to answer. The end time only ever moves later, never earlier, so a bid cannot cut an
     * auction short.
     */
    static Instant extendedEndTime(Instant endTime, Instant now) {
        Instant floor = now.plus(ANTI_SNIPE_WINDOW);
        return endTime.isBefore(floor) ? floor : endTime;
    }

    /** True when a bid at {@code now} would push {@code endTime} out. Used by tests and the UI. */
    public static boolean wouldExtend(Instant endTime, Instant now) {
        return endTime.isBefore(now.plus(ANTI_SNIPE_WINDOW));
    }
}
