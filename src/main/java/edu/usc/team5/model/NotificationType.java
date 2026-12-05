package edu.usc.team5.model;

/**
 * Kinds of notification, mirroring the Notifications.type column in db/mysql/schema.sql.
 *
 * The bidding lifecycle raises OUTBID (someone passed you), WON (you won an auction), SOLD
 * (your listing sold), EXPIRED (your listing ended with no bids) and QUEUE_ADMITTED (a seat
 * opened up in a full auction). The dashboard team owns reading and displaying them.
 *
 * AUCTION_STARTED (an auction you are part of has started) and LISTING_REMOVED (an admin
 * removed a listing you were selling or bidding on) come from the High-Level Requirements.
 * ListingService raises AUCTION_STARTED for the seller when a listing goes live, and
 * ListingRemovalService raises LISTING_REMOVED for the seller and every bidder.
 */
public enum NotificationType {
    OUTBID,
    WON,
    SOLD,
    EXPIRED,
    QUEUE_ADMITTED,
    AUCTION_STARTED,
    LISTING_REMOVED
}
