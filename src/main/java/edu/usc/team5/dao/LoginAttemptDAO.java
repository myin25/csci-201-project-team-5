package edu.usc.team5.dao;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SQL for the LoginAttempts table, which the login rate limit reads. Each row is one try at
 * logging in. Rows are only ever added, then deleted by {@code LoginAttemptCleaner} once they
 * are too old to matter.
 *
 * <p>The type parameter is {@code Instant} because the only thing the rate limit needs back
 * from a row is when it happened.
 */
public class LoginAttemptDAO extends BaseDAO<Instant> {

    public LoginAttemptDAO() {
        super("LoginAttempts", "attempt_id");
    }

    @Override
    protected Instant mapRow(ResultSet rs) throws SQLException {
        return getInstant(rs, "attempted_at");
    }

    public void record(String username, String ipAddress, boolean success, Instant when) throws SQLException {
        insert("INSERT INTO LoginAttempts (username, ip_address, success, attempted_at) VALUES (?, ?, ?, ?)",
            username, ipAddress, success, when);
    }

    /** When this username last logged in successfully at or after {@code since}, if it did. */
    public Optional<Instant> lastSuccessSince(String username, Instant since) throws SQLException {
        return queryOne("SELECT attempted_at FROM LoginAttempts "
            + "WHERE username = ? AND success = TRUE AND attempted_at >= ? "
            + "ORDER BY attempted_at DESC LIMIT 1", username, since);
    }

    /** The newest {@code limit} failed attempts for this username after {@code since}, newest first. */
    public List<Instant> recentFailures(String username, Instant since, int limit) throws SQLException {
        return queryList("SELECT attempted_at FROM LoginAttempts "
            + "WHERE username = ? AND success = FALSE AND attempted_at > ? "
            + "ORDER BY attempted_at DESC LIMIT " + limit, username, since);
    }

    /** Deletes attempts older than {@code cutoff} and returns how many went. */
    public int deleteOlderThan(Instant cutoff) throws SQLException {
        return update("DELETE FROM LoginAttempts WHERE attempted_at < ?", cutoff);
    }
}
