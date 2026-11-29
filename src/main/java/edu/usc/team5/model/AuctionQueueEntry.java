package edu.usc.team5.model;

import java.time.Instant;

/**
 * One row of the AuctionQueue table: a user waiting for a bidding seat in a full auction.
 *
 * {@code position} is assigned when the user first joins and never changes, so the queue is
 * strictly first-come-first-served even as people ahead of them leave. Someone who leaves is
 * marked {@link QueueStatus#LEFT} rather than deleted, which keeps the positions of everyone
 * behind them stable and leaves a record of who waited.
 *
 * @param queueId   primary key
 * @param listingId the auction being waited on
 * @param userId    who is waiting
 * @param position  place in line, 1 upwards, in join order
 * @param joinedAt  when they joined the queue
 * @param status    WAITING, ADMITTED (a seat opened up) or LEFT
 */
public record AuctionQueueEntry(
        int queueId,
        int listingId,
        int userId,
        int position,
        Instant joinedAt,
        QueueStatus status) {

    public boolean isWaiting() {
        return status == QueueStatus.WAITING;
    }
}
