package edu.usc.team5.model;

/**
 * Kinds of notification, mirroring the Notifications.type column in db/mysql/schema.sql.
 *
 * The bidding lifecycle raises OUTBID (someone passed you), WON (you won an auction), SOLD
 * (your listing sold), EXPIRED (your listing ended with no bids) and QUEUE_ADMITTED (a seat
 * opened up in a full auction). The dashboard team owns reading and displaying them.
 */
public enum NotificationType {
    OUTBID,
    WON,
    SOLD,
    EXPIRED,
    QUEUE_ADMITTED
}
