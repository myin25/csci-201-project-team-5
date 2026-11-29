package edu.usc.team5.model;

/**
 * Where a user stands in an auction's waiting queue (AuctionQueue.status).
 *
 * An auction holds at most {@code AuctionRoomService.MAX_PARTICIPANTS} live bidders. User 101
 * is parked as WAITING, becomes ADMITTED when a seat frees up, and is LEFT once they walk away
 * or the auction closes.
 */
public enum QueueStatus {
    WAITING,
    ADMITTED,
    LEFT
}
