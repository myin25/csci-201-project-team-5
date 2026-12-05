package edu.usc.team5.scheduler;

import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.realtime.AuctionEvent;
import edu.usc.team5.realtime.AuctionRooms;
import edu.usc.team5.service.AuctionCloserService;
import edu.usc.team5.service.AuctionRoomService;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The background clock of the auction lifecycle, started with the web app and stopped with it.
 *
 * Two jobs:
 * <ul>
 *   <li><b>Closing auctions.</b> An auction ends because time passed, not because anyone
 *       clicked. Every {@link #CLOSE_INTERVAL_SECONDS} seconds this asks
 *       {@link AuctionCloserService} to settle anything whose end time has gone by, then
 *       pushes the result to the browsers still on the page and closes the room, which boots
 *       them out as the requirements ask.</li>
 *   <li><b>Freeing idle seats.</b> A browser that closed stops sending heartbeats. Every
 *       {@link #SWEEP_INTERVAL_SECONDS} seconds this releases those seats and tells whoever was
 *       next in the queue that they can bid now. Without it, a full auction would stay full
 *       because of people who have left.</li>
 * </ul>
 *
 * <p><b>Why a timer at all, rather than closing an auction when the last bid lands.</b> The
 * last bid is exactly the event that does not happen: an auction with no bids in its final
 * minutes has nothing to trigger on. Something has to watch the clock.
 *
 * <p><b>Running more than one Tomcat.</b> Each would run its own copy of these jobs. That is
 * safe but wasteful: closing is idempotent, so the second instance to reach a listing finds it
 * already settled and skips it. If we ever scale out for real, the jobs want a lock table or a
 * single leader instead.
 *
 * <p>Each tick catches everything. An exception that escaped would cancel the schedule for the
 * life of the process, and auctions would quietly stop closing: the kind of failure nobody
 * notices until a seller asks where their money is.
 */
@WebListener
public class AuctionJobs implements ServletContextListener {

    private static final Logger LOG = Logger.getLogger(AuctionJobs.class.getName());

    /**
     * How often to look for auctions to close. Two seconds keeps "the auction ended" close
     * enough to the countdown hitting zero that the page does not look stuck, without hammering
     * the database: the query is one indexed lookup on (status, end_time).
     */
    public static final int CLOSE_INTERVAL_SECONDS = 2;

    /** How often to free seats whose browsers have gone quiet. */
    public static final int SWEEP_INTERVAL_SECONDS = 20;

    private ScheduledExecutorService scheduler;
    private AuctionCloserService closer;
    private AuctionRoomService rooms;

    @Override
    public void contextInitialized(ServletContextEvent event) {
        closer = new AuctionCloserService();
        rooms = new AuctionRoomService();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "auction-jobs");
            // A daemon thread never keeps the JVM alive, so a failed shutdown cannot stop
            // Tomcat from exiting.
            thread.setDaemon(true);
            return thread;
        });

        scheduler.scheduleWithFixedDelay(this::closeDueAuctions, CLOSE_INTERVAL_SECONDS,
            CLOSE_INTERVAL_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::sweepIdleSeats, SWEEP_INTERVAL_SECONDS,
            SWEEP_INTERVAL_SECONDS, TimeUnit.SECONDS);

        LOG.info("Auction jobs started: closing every " + CLOSE_INTERVAL_SECONDS
            + "s, idle sweep every " + SWEEP_INTERVAL_SECONDS + "s");
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (scheduler == null) {
            return;
        }
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        LOG.info("Auction jobs stopped");
    }

    // ---------------------------------------------------------------- the jobs

    /**
     * Settles auctions whose time is up and tells the rooms.
     *
     * {@code scheduleWithFixedDelay} starts the next tick only after this one returns, so a
     * slow sweep cannot stack up ticks on top of each other.
     */
    private void closeDueAuctions() {
        try {
            List<AuctionOutcome> outcomes = closer.closeDueAuctions();
            for (AuctionOutcome outcome : outcomes) {
                AuctionRooms.get().closeRoom(outcome.listingId(),
                    AuctionEvent.auctionEnded(outcome, endingMessage(outcome)));
            }
            if (!outcomes.isEmpty()) {
                LOG.info("Closed " + outcomes.size() + " auction(s)");
            }
        } catch (Exception e) {
            // Includes the SQLExceptions thrown while Tomcat is tearing the connection pool
            // down around us during a shutdown.
            LOG.log(Level.WARNING, "Auction closing pass failed; will retry next tick", e);
        }
    }

    /** Frees abandoned seats and tells whoever moved up the queue. */
    private void sweepIdleSeats() {
        try {
            List<AuctionRoomService.Admission> admitted = rooms.sweepIdleSeats();
            for (AuctionRoomService.Admission admission : admitted) {
                AuctionRooms.get().sendToUser(admission.listingId(), admission.userId(),
                    AuctionEvent.queueUpdate(admission.listingId(), true, 0, 0,
                        "A spot opened up. You can bid now."));
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Idle seat sweep failed; will retry next tick", e);
        }
    }

    /** The sentence the page shows when the auction ends. */
    private static String endingMessage(AuctionOutcome outcome) {
        return switch (outcome.ending()) {
            case SOLD -> "Auction ended. The tickets sold for $" + outcome.amount() + ".";
            case PAYMENT_FAILED -> "Auction ended, but the payment did not go through, so the "
                + "tickets stayed with the seller.";
            case EXPIRED -> "Auction ended without a sale.";
            case DUPLICATE_TICKET -> "Auction ended without a sale. The highest bidder already has a ticket for this game.";
            case CANCELLED -> "An admin removed this listing.";
            case SKIPPED -> "Auction ended.";
        };
    }
}
