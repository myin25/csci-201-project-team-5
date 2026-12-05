package edu.usc.team5.service;

import edu.usc.team5.dao.BidDAO;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.dao.TicketDAO;
import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * An admin removing a listing ("An admin can delete any listing, which removes it for all
 * users. This should send a notification to the users removed." - High-Level Requirements).
 *
 * <p>Removing is a lot like closing an auction, so it follows {@link AuctionCloserService}:
 * one transaction that locks the listing row, re-checks it is still ACTIVE, marks it
 * CANCELLED, gives the tickets back to the seller, frees every bidding seat and queue spot,
 * and saves a LISTING_REMOVED notification for the seller, participants, and past bidders. Because the
 * row is locked first, a bid arriving at the same moment either lands before the removal or is
 * refused after it; it can never sneak in afterwards.
 *
 * <p>No money moves: bids only check a balance, they never reserve it, so there is nothing to
 * refund. Like the closer, this class knows nothing about WebSockets; the servlet tells the
 * open auction pages once the transaction has committed.
 */
public class ListingRemovalService {

    /** Why a listing could not be removed. The message is shown to the admin. */
    public static class RemovalException extends Exception {
        private final int status;

        public RemovalException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    private final ListingDAO listings;
    private final BidDAO bids;
    private final TicketDAO tickets;
    private final AuctionRoomService rooms;
    private final NotificationService notifications;

    public ListingRemovalService() {
        this(new ListingDAO(), new BidDAO(), new TicketDAO(), new AuctionRoomService(),
            NotificationService.getInstance());
    }

    /** For tests: pass mocks. */
    public ListingRemovalService(ListingDAO listings, BidDAO bids, TicketDAO tickets,
                                 AuctionRoomService rooms, NotificationService notifications) {
        this.listings = listings;
        this.bids = bids;
        this.tickets = tickets;
        this.rooms = rooms;
        this.notifications = notifications;
    }

    /**
     * Removes a running listing.
     *
     * @return the outcome to broadcast to the auction page (ending CANCELLED)
     * @throws RemovalException 404 if the listing does not exist, 409 if it already ended
     */
    public AuctionOutcome removeListing(int listingId) throws RemovalException, SQLException {
        // Db.inTransaction only lets SQLException through, so the "why not" travels back as a
        // value and is thrown out here.
        AuctionOutcome[] result = new AuctionOutcome[1];
        RemovalException[] refused = new RemovalException[1];
        Db.inTransaction(conn -> {
            try {
                result[0] = removeLocked(conn, listingId);
            } catch (RemovalException e) {
                refused[0] = e;
            }
            return null;
        });
        if (refused[0] != null) {
            throw refused[0];
        }
        return result[0];
    }

    /**
     * The removal itself, inside the transaction. Package-private so a test can run it with
     * mock DAOs and no database.
     */
    AuctionOutcome removeLocked(Connection conn, int listingId)
            throws RemovalException, SQLException {
        Optional<Listing> found = listings.findForUpdate(conn, listingId);
        if (found.isEmpty()) {
            throw new RemovalException(404, "That listing no longer exists");
        }
        Listing listing = found.get();

        if (!listing.isActive() || !Clock.now().isBefore(listings.gameKickoff(conn, listing.getGameId()))) {
            throw new RemovalException(409, "That listing has already ended");
        }

        int sellerId = listing.getSellerId();
        Set<Integer> affectedUsers = new LinkedHashSet<>(rooms.currentParticipantIds(conn, listingId));
        affectedUsers.addAll(bids.findOtherBidderIds(conn, listingId, sellerId));
        affectedUsers.remove(sellerId);
        listings.finish(conn, listingId, ListingStatus.CANCELLED);
        tickets.returnToSeller(conn, listingId, sellerId);
        rooms.closeRoom(conn, listingId);

        notifications.listingRemoved(conn, sellerId, listingId, true);
        for (int userId : affectedUsers) {
            notifications.listingRemoved(conn, userId, listingId, false);
        }

        return AuctionOutcome.cancelled(listingId, sellerId);
    }
}
