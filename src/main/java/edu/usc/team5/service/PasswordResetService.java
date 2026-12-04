package edu.usc.team5.service;

import edu.usc.team5.dao.PasswordResetDAO;
import edu.usc.team5.dao.PasswordResetDAO.ResetCode;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Validator;
import org.mindrot.jbcrypt.BCrypt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * "Forgot password": email the user a 6-digit code, then let them set a new password with it.
 *
 * Safety rules:
 * <ul>
 *   <li>the code is stored only as a SHA-256 hash, lasts 10 minutes and works once</li>
 *   <li>each code gets 5 guesses, counted before the guess is checked and in one database
 *       step, so it cannot be found by trying all 1,000,000 values, even all at once</li>
 *   <li>the answer is the same whether or not the email has an account, so this cannot be used
 *       to find out who is registered</li>
 * </ul>
 */
public class PasswordResetService {

    public static final Duration CODE_LIFETIME = Duration.ofMinutes(10);
    public static final Duration RESEND_WAIT = Duration.ofSeconds(60);
    public static final int MAX_ATTEMPTS = 5;
    private static final String INVALID = "That code is invalid or has expired. Request a new one.";

    private final UserDAO userDao;
    private final PasswordResetDAO resetDao;
    private final EmailService email;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService() {
        this(new UserDAO(), new PasswordResetDAO(), new EmailService());
    }

    public PasswordResetService(UserDAO userDao, PasswordResetDAO resetDao, EmailService email) {
        this.userDao = userDao;
        this.resetDao = resetDao;
        this.email = email;
    }

    /** Step 1. Emails a code if the address belongs to an account. Says nothing either way. */
    public void requestReset(String emailAddress) throws SQLException {
        if (emailAddress == null || emailAddress.isBlank()) {
            return;
        }
        Optional<User> found = userDao.findByEmail(emailAddress.trim());
        if (found.isEmpty()) {
            return;
        }
        User user = found.get();
        String key = key(user.email());
        Instant now = Clock.now();
        Optional<ResetCode> existing = resetDao.findUnused(key);
        if (existing.isPresent()) {
            Instant sentAt = existing.get().expiresAt().minus(CODE_LIFETIME);
            if (now.isBefore(sentAt.plus(RESEND_WAIT))) {
                return; // a code was just sent; do not let someone flood the inbox
            }
        }
        String code = String.format("%06d", random.nextInt(1_000_000));
        resetDao.replaceCode(key, user.userId(), hash(code), now.plus(CODE_LIFETIME));
        try {
            email.send(user.email(), "Your password reset code",
                "Your password reset code is " + code + ". It expires in 10 minutes.\n\n"
                + "If you did not ask to reset your password, you can ignore this email.");
        } catch (Exception e) {
            // Do not tell the browser: that would reveal the account exists. Log it for the team.
            System.err.println("Could not send password reset email: " + e);
        }
    }

    /** Step 2. Sets the new password if the code is right. */
    public void confirmReset(String emailAddress, String code, String newPassword, String confirmPassword)
            throws SQLException {
        if (!Validator.isValidPassword(newPassword)) {
            throw new ApiException(400, "New password must be at least "
                + Validator.MIN_PASSWORD_LENGTH + " characters");
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new ApiException(400, "New passwords do not match");
        }
        if (emailAddress == null || code == null) {
            throw new ApiException(400, INVALID);
        }
        User user = userDao.findByEmail(emailAddress.trim()).orElseThrow(() -> new ApiException(400, INVALID));
        ResetCode saved = resetDao.findUnused(key(user.email())).orElseThrow(() -> new ApiException(400, INVALID));

        Instant now = Clock.now();
        if (!now.isBefore(saved.expiresAt())) {
            resetDao.markUsed(saved.verificationId(), now);
            throw new ApiException(400, INVALID);
        }
        // Use up a guess before checking the code, in one database step, so a burst of guesses
        // sent at the same moment cannot all slip past the limit.
        if (!resetDao.useAttempt(saved.verificationId(), MAX_ATTEMPTS)) {
            resetDao.markUsed(saved.verificationId(), now);
            throw new ApiException(400, INVALID);
        }
        boolean matches = MessageDigest.isEqual(
            hash(code.trim()).getBytes(StandardCharsets.UTF_8),
            saved.tokenHash().getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            throw new ApiException(400, INVALID);
        }
        userDao.updatePasswordHash(user.userId(), BCrypt.hashpw(newPassword, BCrypt.gensalt()));
        resetDao.markUsed(saved.verificationId(), now);
    }

    /** EmailVerifications rows are looked up by email, so always store and search lower case. */
    private static String key(String emailAddress) {
        return emailAddress.trim().toLowerCase(Locale.ROOT);
    }

    /** SHA-256 as 64 hex characters, matching EmailVerifications.token_hash CHAR(64). */
    static String hash(String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest(code.getBytes(StandardCharsets.UTF_8))) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
