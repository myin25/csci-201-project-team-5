package edu.usc.team5.service;

import edu.usc.team5.dao.SignupDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Validator;
import org.mindrot.jbcrypt.BCrypt;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Locale;

/** Send a USC email code first; create the account only after proving email ownership. */
public class SignupService {
    public record SignupRequest(String firstName, String lastName, String username,
            String email, String password, String confirmPassword, String code) {}
    private static final String INVALID = "That code is invalid or has expired. Request a new one.";
    private final UserDAO users;
    private final SignupDAO codes;
    private final EmailService email;
    private final SecureRandom random = new SecureRandom();

    public SignupService() { this(new UserDAO(), new SignupDAO(), new EmailService()); }
    public SignupService(UserDAO users, SignupDAO codes, EmailService email) {
        this.users = users; this.codes = codes; this.email = email;
    }

    private String normalizeEmail(String value) {
        String key = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (!Validator.isUscEmail(key)) throw new ApiException(400, "Use a valid @usc.edu email address");
        return key;
    }

    /** Synchronization enforces resend wait within this servlet instance. */
    public synchronized void requestCode(String address) throws SQLException {
        String key = normalizeEmail(address);
        if (users.findByEmail(key).isPresent()) throw new ApiException(409, "Email is already registered");
        Instant now = Clock.now();
        var existing = codes.findUnused(key);
        if (existing.isPresent() && now.isBefore(existing.get().expiresAt()
                .minus(PasswordResetService.CODE_LIFETIME).plus(PasswordResetService.RESEND_WAIT))) {
            throw new ApiException(429, "Wait 60 seconds before requesting another code");
        }
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        codes.replaceSignupCode(key, PasswordResetService.hash(code),
            now.plus(PasswordResetService.CODE_LIFETIME));
        try {
            email.send(key, "Your Trojan Ticket Exchange signup code",
                "Your signup verification code is " + code + ". It expires in 10 minutes. "
                + "If you did not request this code, ignore this email.");
        } catch (Exception e) {
            // Retire an undelivered code; do not expose mail credentials/provider details.
            var saved = codes.findUnused(key);
            if (saved.isPresent()) codes.markUsed(saved.get().verificationId(), now);
            throw new ApiException(503, "Could not send your code. Please try again.");
        }
    }

    public User signup(SignupRequest body) throws SQLException {
        String key = normalizeEmail(body.email());
        if (!Validator.isValidName(body.firstName()) || !Validator.isValidName(body.lastName()))
            throw new ApiException(400, "First and last name are required (maximum 50 characters each)");
        String username = body.username() == null ? "" : body.username().trim();
        if (!Validator.isValidUsername(username))
            throw new ApiException(400, "Username must be 3-30 letters, numbers, or underscores");
        if (!Validator.isValidPassword(body.password())
                || body.password().getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ApiException(400, "Password must have at least 8 characters and at most 72 UTF-8 bytes");
        if (!body.password().equals(body.confirmPassword())) throw new ApiException(400, "Passwords do not match");
        if (users.findByUsername(username).isPresent()) throw new ApiException(409, "Username is already taken");
        if (users.findByEmail(key).isPresent()) throw new ApiException(409, "Email is already registered");
        var saved = codes.findUnused(key).orElseThrow(() -> new ApiException(400, INVALID));
        Instant now = Clock.now();
        if (!now.isBefore(saved.expiresAt()) || saved.attempts() >= PasswordResetService.MAX_ATTEMPTS)
            throw new ApiException(400, INVALID);
        // Use up a guess before checking the code, in one database step (same as password reset),
        // so a burst of guesses sent at the same moment cannot all slip past the 5-guess limit.
        if (!codes.useAttempt(saved.verificationId(), PasswordResetService.MAX_ATTEMPTS))
            throw new ApiException(400, INVALID);
        String code = body.code() == null ? "" : body.code().trim();
        String hash = PasswordResetService.hash(code);
        if (!code.matches("[0-9]{6}") || !MessageDigest.isEqual(
                hash.getBytes(StandardCharsets.UTF_8), saved.tokenHash().getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(400, INVALID);
        }
        try {
            User created = codes.createVerified(saved.verificationId(), key, hash, username,
                BCrypt.hashpw(body.password(), BCrypt.gensalt()), body.firstName().trim(),
                body.lastName().trim(), now);
            if (created == null) throw new ApiException(400, INVALID);
            return created;
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState()) || e.getErrorCode() == 1062)
                throw new ApiException(409, "Username or email is already registered");
            throw e;
        }
    }
}
