package edu.usc.team5.service;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The notifications the auction lifecycle raises.
 *
 * Bidding and closing depend on this interface rather than on a notification class, for two
 * reasons. The dashboard team owns the full NotificationService (unread counts, marking read,
 * pushing to a logged-in user's bell, emailing people who are offline); when that lands, it
 * implements this interface and {@link DbAuctionNotifier} is replaced in one line. And in unit
 * tests a fake notifier makes "the previous leader was told exactly once" something a test can
 * assert, instead of something a developer has to read the code to believe.
 *
 * <p>Every method takes the open {@link Connection} of the auction transaction, so a
 * notification is written in the same commit as the bid or the sale that caused it. A user
 * never sees "you were outbid" for a bid that then rolled back.
 */
public interface AuctionNotifier {

    /** Someone passed {@code userId} as the highest bidder on an auction still running. */
    void outbid(Connection conn, int userId, int listingId, BigDecimal newPrice)
            throws SQLException;

    /** {@code userId} won an auction and has been charged. */
    void won(Connection conn, int userId, int listingId, BigDecimal amount) throws SQLException;

    /** A seller's listing sold and they have been paid. */
    void sold(Connection conn, int sellerId, int listingId, BigDecimal amount) throws SQLException;

    /** A seller's listing ended with no bids, so the tickets are back with them. */
    void expired(Connection conn, int sellerId, int listingId) throws SQLException;

    /**
     * An auction ended with a winner who could not pay, so the sale did not go through. The
     * seller keeps the tickets and the winner gets nothing.
     */
    void paymentFailed(Connection conn, int userId, int listingId, BigDecimal amount)
            throws SQLException;

    void duplicateTicket(Connection conn, int userId, int listingId) throws SQLException;

    void bundleExpired(Connection conn, int userId, int listingId) throws SQLException;

    /** {@code userId} bid on an auction that someone else won. */
    void lostAuction(Connection conn, int userId, int listingId) throws SQLException;

    /** A bidding seat opened up in a full auction and {@code userId} was let in. */
    void queueAdmitted(Connection conn, int userId, int listingId) throws SQLException;
}
