package edu.usc.team5.dao;

import edu.usc.team5.util.Db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;

/**
 * Password reset codes. They live in EmailVerifications with type 'PASSWORD_RESET', next to
 * the sign-up codes (type 'SIGNUP'), which this class never reads or changes. If the sign-up
 * code ends up with its own EmailVerificationDAO, these methods can move into it.
 */
public class PasswordResetDAO extends BaseDAO<PasswordResetDAO.ResetCode> {

    private final String type;

    /** A saved reset code. Only the SHA-256 hash of the code is stored. */
    public record ResetCode(int verificationId, String email, String tokenHash, int attempts,
                            Instant expiresAt) {
    }

    public PasswordResetDAO() {
        this("PASSWORD_RESET");
    }

    /** Shared code storage; each purpose remains isolated. */
    protected PasswordResetDAO(String type) {
        super("EmailVerifications", "verification_id");
        if (!"SIGNUP".equals(type) && !"PASSWORD_RESET".equals(type)) {
            throw new IllegalArgumentException("Unknown verification purpose");
        }
        this.type = type;
    }

    @Override
    protected ResetCode mapRow(ResultSet rs) throws SQLException {
        return new ResetCode(
            rs.getInt("verification_id"),
            rs.getString("email"),
            rs.getString("token_hash"),
            rs.getInt("attempts"),
            getInstant(rs, "expires_at"));
    }

    /** Saves a new code and removes any unused one the email already had, so only the newest works. */
    public void replaceCode(String email, int userId, String tokenHash, Instant expiresAt) throws SQLException {
        Db.inTransaction(conn -> {
            replaceCode(conn, email, userId, tokenHash, expiresAt);
            return null;
        });
    }

    public void replaceCode(Connection conn, String email, int userId, String tokenHash, Instant expiresAt)
            throws SQLException {
        update(conn, "DELETE FROM EmailVerifications WHERE email = ? AND type = ? AND used_at IS NULL",
            email, type);
        insert(conn,
            "INSERT INTO EmailVerifications (email, user_id, token_hash, type, attempts, expires_at) "
            + "VALUES (?, ?, ?, ?, 0, ?)",
            email, userId, tokenHash, type, expiresAt);
    }

    /** The email's current unused reset code, if it has one. */
    public Optional<ResetCode> findUnused(String email) throws SQLException {
        try (Connection conn = getConnection()) {
            return findUnused(conn, email);
        }
    }

    public Optional<ResetCode> findUnused(Connection conn, String email) throws SQLException {
        return queryOne(conn,
            "SELECT * FROM EmailVerifications WHERE email = ? AND type = ? AND used_at IS NULL "
            + "ORDER BY verification_id DESC",
            email, type);
    }

    /**
     * Uses up one guess on a code, before the code is checked. Returns false if the code has no
     * guesses left (or was already used), in which case the guess must be refused.
     *
     * The check and the count happen in one UPDATE, so the database does them one request at a
     * time. If hundreds of guesses arrive at once, only the first {@code maxAttempts} get through;
     * reading the count first and adding to it afterwards would let them all through.
     */
    public boolean useAttempt(int verificationId, int maxAttempts) throws SQLException {
        try (Connection conn = getConnection()) {
            return useAttempt(conn, verificationId, maxAttempts);
        }
    }

    public boolean useAttempt(Connection conn, int verificationId, int maxAttempts) throws SQLException {
        return update(conn,
            "UPDATE EmailVerifications SET attempts = attempts + 1 "
            + "WHERE verification_id = ? AND attempts < ? AND used_at IS NULL",
            verificationId, maxAttempts) == 1;
    }

    /** Retires a code so it can never be used again (after success, expiry, or too many guesses). */
    public void markUsed(int verificationId, Instant when) throws SQLException {
        try (Connection conn = getConnection()) {
            markUsed(conn, verificationId, when);
        }
    }

    public void markUsed(Connection conn, int verificationId, Instant when) throws SQLException {
        update(conn, "UPDATE EmailVerifications SET used_at = ? WHERE verification_id = ?", when, verificationId);
    }
}
