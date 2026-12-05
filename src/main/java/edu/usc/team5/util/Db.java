package edu.usc.team5.util;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

/**
 * Shared database connection pool (HikariCP).
 *
 * Opening a new database connection is slow, so the pool keeps a few open and lends them out.
 * Always use try-with-resources so the connection goes back to the pool:
 *
 * <pre>
 * try (Connection c = Db.getConnection()) { ... }
 * </pre>
 *
 * For several statements that must succeed or fail together (placing a bid, closing an
 * auction), use {@link #inTransaction(SqlWork)}.
 *
 * Settings come from environment variables DB_URL, DB_USERNAME, DB_PASSWORD (production on
 * Vercel/Supabase) or, if those are missing, from src/main/resources/db.properties (local).
 * The same code therefore runs against MySQL locally and Postgres in production.
 */
public final class Db {

    private static volatile HikariDataSource pool;

    private Db() {}

    /** Borrows a connection from the pool. Close it (try-with-resources) to return it. */
    public static Connection getConnection() throws SQLException {
        return pool().getConnection();
    }

    /**
     * Runs {@code work} inside one transaction: commits if it returns normally, rolls back
     * every change if it throws. Returns whatever {@code work} returns (use null if nothing).
     *
     * <pre>
     * BidResult r = Db.inTransaction(conn -> {
     *     int updated = listingDao.conditionalRaise(conn, listingId, bidderId, amount);
     *     if (updated == 0) return BidResult.TOO_LOW;   // nothing written, still commits cleanly
     *     bidDao.insert(conn, bid);
     *     return BidResult.ACCEPTED;
     * });
     * </pre>
     */
    public static <T> T inTransaction(SqlWork<T> work) throws SQLException {
        try (Connection conn = getConnection()) {
            boolean oldAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = work.run(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(oldAutoCommit);
            }
        }
    }

    /** How many times {@link #inTransactionRetrying} runs the work before giving up. */
    static final int MAX_ATTEMPTS = 3;

    /**
     * {@link #inTransaction} that runs the work again when the database aborted it to break a
     * deadlock or a serialization conflict.
     *
     * Two bids can lock the same user rows in opposite orders: each bid locks its own bidder's
     * row, then writes an outbid notification whose foreign key needs the other user's row.
     * The database spots the cycle and rolls one of them back. Both MySQL and PostgreSQL say
     * the losing transaction can simply be run again, so we do, instead of turning a timing
     * accident into a failed bid.
     *
     * Only for work whose every effect goes through {@code conn}: a rolled-back attempt must
     * leave nothing behind. Notifications qualify, because NotificationService delivers them
     * only after the transaction commits.
     */
    public static <T> T inTransactionRetrying(SqlWork<T> work) throws SQLException {
        return retryOnConflict(() -> inTransaction(work));
    }

    /** One database call, for {@link #retryOnConflict}. */
    interface SqlCall<T> {
        T call() throws SQLException;
    }

    /** The retry loop, split out so a test can drive it without a database. */
    static <T> T retryOnConflict(SqlCall<T> call) throws SQLException {
        for (int attempt = 1; ; attempt++) {
            try {
                return call.call();
            } catch (SQLException e) {
                if (attempt >= MAX_ATTEMPTS || !isRetryable(e)) {
                    throw e;
                }
                try {
                    Thread.sleep(20L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    /**
     * True for a deadlock or serialization failure: SQLState 40001 (MySQL deadlock, any
     * serialization failure), 40P01 (PostgreSQL deadlock) or MySQL error 1213. Checks the
     * causes too, since drivers sometimes wrap the original error.
     */
    static boolean isRetryable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                String state = sql.getSQLState();
                if ("40001".equals(state) || "40P01".equals(state) || sql.getErrorCode() == 1213) {
                    return true;
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    /** Closes the pool. Called once when the web app shuts down (see DbShutdownListener). */
    public static synchronized void shutdown() {
        if (pool != null) {
            pool.close();
            pool = null;
        }
    }

    private static HikariDataSource pool() {
        HikariDataSource p = pool;
        if (p == null) {
            synchronized (Db.class) {
                p = pool;
                if (p == null) {
                    p = createPool();
                    pool = p;
                }
            }
        }
        return p;
    }

    private static HikariDataSource createPool() {
        Properties file = loadPropertiesFile();
        String url = setting("DB_URL", "db.url", file);
        if (url == null || url.isBlank()) {
            throw new IllegalStateException(
                "No database configured. Copy src/main/resources/db.properties.example to "
                + "db.properties and fill it in, or set the DB_URL environment variable.");
        }

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(setting("DB_USERNAME", "db.username", file));
        config.setPassword(setting("DB_PASSWORD", "db.password", file));
        // Tomcat loads web apps in their own class loader, so name the driver explicitly
        // instead of relying on JDBC auto-discovery.
        if (url.startsWith("jdbc:mysql:")) {
            config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        } else if (url.startsWith("jdbc:postgresql:")) {
            config.setDriverClassName("org.postgresql.Driver");
        }
        // Supabase's Session pooler allows only 15 connections in total, and Vercel can run
        // several copies of the app at once, so production sets DB_POOL_SIZE low (e.g. 3).
        // Idle connections are also closed after a minute so a quiet copy gives its back.
        config.setMaximumPoolSize(poolSize(setting("DB_POOL_SIZE", "db.poolSize", file)));
        config.setMinimumIdle(0);
        config.setIdleTimeout(60_000);
        config.setPoolName("ticket-auction");
        return new HikariDataSource(config);
    }

    /** DB_POOL_SIZE if it is a positive number, otherwise 10. */
    static int poolSize(String value) {
        try {
            int size = Integer.parseInt(value == null ? "" : value.trim());
            return size > 0 ? size : 10;
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    private static String setting(String envName, String propertyName, Properties file) {
        String env = System.getenv(envName);
        return (env != null && !env.isBlank()) ? env : file.getProperty(propertyName);
    }

    private static Properties loadPropertiesFile() {
        Properties props = new Properties();
        try (InputStream in = Db.class.getClassLoader().getResourceAsStream("db.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read db.properties", e);
        }
        return props;
    }
}
