package edu.usc.team5.dao;

import edu.usc.team5.model.User;
import edu.usc.team5.util.Db;
import java.sql.SQLException;
import java.time.Instant;

/** Signup codes reuse reset-code storage, but only read/write rows with type SIGNUP. */
public class SignupDAO extends PasswordResetDAO {
    public SignupDAO() { super("SIGNUP"); }

    /** Before registration there is no user_id; reset-code APIs retain their original signatures. */
    public void replaceSignupCode(String email, String hash, Instant expiresAt) throws SQLException {
        Db.inTransaction(conn -> {
            update(conn, "DELETE FROM EmailVerifications WHERE email = ? AND type = 'SIGNUP' AND used_at IS NULL", email);
            insert(conn, "INSERT INTO EmailVerifications (email, token_hash, type, attempts, expires_at) "
                + "VALUES (?, ?, 'SIGNUP', 0, ?)", email, hash, expiresAt);
            return null;
        });
    }

    /** Atomically consumes a still-valid code and creates a verified user.
     * A failed insert rolls back consumption, so a corrected signup can retry.
     * The conditional update permits only one completion even with simultaneous requests.
     */
    public User createVerified(int verificationId, String email, String tokenHash,
            String username, String passwordHash, String firstName, String lastName,
            Instant now) throws SQLException {
        return Db.inTransaction(conn -> {
            int consumed = update(conn,
                "UPDATE EmailVerifications SET used_at = ? WHERE verification_id = ? "
                + "AND email = ? AND type = 'SIGNUP' AND token_hash = ? "
                + "AND used_at IS NULL AND attempts < 5 AND expires_at > ?",
                now, verificationId, email, tokenHash, now);
            if (consumed != 1) return null;
            User user = new UserDAO().createVerified(conn, username, email, passwordHash,
                firstName, lastName, now);
            update(conn, "UPDATE EmailVerifications SET user_id = ? WHERE verification_id = ?",
                user.userId(), verificationId);
            return user;
        });
    }

    /** Do not count attempts against password-reset rows or already consumed codes. */
    @Override
    public void addAttempt(int id) throws SQLException {
        update("UPDATE EmailVerifications SET attempts = attempts + 1 "
            + "WHERE verification_id = ? AND type = 'SIGNUP' AND used_at IS NULL AND attempts < 5", id);
    }
}
