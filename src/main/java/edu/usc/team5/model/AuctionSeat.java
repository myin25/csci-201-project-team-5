package edu.usc.team5.model;

/**
 * The answer to "can I bid in this auction right now?".
 *
 * An auction holds at most {@code AuctionRoomService.MAX_PARTICIPANTS} live bidders. Everyone
 * can watch an auction and see prices move; this says whether the viewer is one of the bidders
 * or is parked in the waiting queue behind them.
 *
 * @param admitted    true if the user holds a bidding seat; false if they are queued
 * @param position    place in the waiting queue (1 = next in line), or 0 when admitted
 * @param queueLength how many users are waiting in total, so the page can say "3 of 12"
 */
public record AuctionSeat(boolean admitted, int position, int queueLength) {

    public static AuctionSeat admitted(int queueLength) {
        return new AuctionSeat(true, 0, queueLength);
    }

    public static AuctionSeat waiting(int position, int queueLength) {
        return new AuctionSeat(false, position, queueLength);
    }
}
