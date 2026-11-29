package edu.usc.team5.scheduler;

import edu.usc.team5.dao.LoginAttemptDAO;
import edu.usc.team5.util.Clock;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Once an hour, deletes login attempts older than a day. The rate limit only looks back 10
 * minutes, so older rows are dead weight; keeping a day of them leaves time to look into abuse.
 */
@WebListener
public class LoginAttemptCleaner implements ServletContextListener {

    private static final Logger LOG = Logger.getLogger(LoginAttemptCleaner.class.getName());
    static final Duration KEEP = Duration.ofDays(1);

    private final LoginAttemptDAO attempts = new LoginAttemptDAO();
    private ScheduledExecutorService scheduler;

    @Override
    public void contextInitialized(ServletContextEvent event) {
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "login-attempt-cleaner");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::clean, 5, 60, TimeUnit.MINUTES);
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    /** Catches everything: an exception that escaped would silently cancel the schedule. */
    void clean() {
        try {
            int deleted = attempts.deleteOlderThan(Clock.now().minus(KEEP));
            if (deleted > 0) {
                LOG.fine(() -> "Deleted " + deleted + " old login attempts");
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not delete old login attempts", e);
        }
    }
}
