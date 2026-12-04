package edu.usc.team5.service;

import edu.usc.team5.dao.LoginAttemptDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import edu.usc.team5.util.Validator;
import org.mindrot.jbcrypt.BCrypt;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Checks a username and password. Signing up lives in its own service, so the two halves of
 * the account work never edit the same file.
 *
 * Safety rules:
 * <ul>
 *   <li>a wrong password and an unknown username get the same message, so nobody can use the
 *       login form to find out which usernames exist</li>
 *   <li>an unknown username still runs one BCrypt check, so it takes as long as a wrong
 *       password and the timing gives nothing away either</li>
 *   <li>5 failed tries within 10 minutes lock that username until the oldest of them is 10
 *       minutes old. A successful login starts the count over. While locked, tries are not
 *       checked or recorded, so a locked-out attacker cannot keep extending the lock</li>
 * </ul>
 */
public class AuthService {

    public static final int MAX_FAILURES = 5;
    public static final Duration FAILURE_WINDOW = Duration.ofMinutes(10);
    static final String INVALID = "Invalid username or password";

    /**
     * A real BCrypt hash of a random string, with the same cost (10) as stored passwords. Checking
     * against it costs the same time as checking a real account, and it can never match.
     */
    private static final String DUMMY_HASH = BCrypt.hashpw(Long.toString(System.nanoTime()), BCrypt.gensalt(10));

    private final UserDAO userDao;
    private final LoginAttemptDAO attempts;

    public AuthService() {
        this(new UserDAO(), new LoginAttemptDAO());
    }

    public AuthService(UserDAO userDao, LoginAttemptDAO attempts) {
        this.userDao = userDao;
        this.attempts = attempts;
    }

    /**
     * Returns the user if the password is right.
     *
     * @param ipAddress where the request came from; only stored, for looking into abuse later
     * @throws ApiException 400 if a field is empty, 401 if the login is wrong, 429 if locked
     */
    public User login(String username, String password, String ipAddress) throws SQLException {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new ApiException(400, "Enter your username and password");
        }
        username = username.trim();
        if (!Validator.isValidUsername(username)) {
            // No account can have this name, so there is nothing to protect or record.
            BCrypt.checkpw(password, DUMMY_HASH);
            throw new ApiException(401, INVALID);
        }
        // MySQL compares usernames ignoring case and Postgres does not, so count attempts on
        // the lowercase name. Otherwise "Tommy" and "tommy" would each get their own 5 tries.
        String key = username.toLowerCase(Locale.ROOT);
        Instant now = Clock.now();
        checkNotLocked(key, now);

        Optional<User> found = userDao.findByUsername(username);
        boolean correct;
        if (found.isPresent()) {
            correct = passwordMatches(password, found.get().passwordHash());
        } else {
            passwordMatches(password, DUMMY_HASH); // same time as a real check; the answer is ignored
            correct = false;
        }
        attempts.record(key, shorten(ipAddress), correct, now);
        if (!correct) {
            throw new ApiException(401, INVALID);
        }
        User user = found.get();
        userDao.updateLastLogin(user.userId(), now);
        return user;
    }

    /** Stops with 429 if this username has had too many recent failures. */
    private void checkNotLocked(String key, Instant now) throws SQLException {
        Instant windowStart = now.minus(FAILURE_WINDOW);
        Instant since = attempts.lastSuccessSince(key, windowStart).orElse(windowStart);
        List<Instant> failures = attempts.recentFailures(key, since, MAX_FAILURES);
        if (failures.size() < MAX_FAILURES) {
            return;
        }
        // The lock lifts when the oldest of these 5 failures leaves the 10-minute window.
        Instant unlockAt = failures.get(MAX_FAILURES - 1).plus(FAILURE_WINDOW);
        long minutes = Math.max(1, (Duration.between(now, unlockAt).getSeconds() + 59) / 60);
        throw new ApiException(429, "Too many failed attempts. Try again in "
            + minutes + (minutes == 1 ? " minute." : " minutes."));
    }

    private static boolean passwordMatches(String password, String hash) {
        if (hash == null) {
            return false;
        }
        try {
            return BCrypt.checkpw(password, hash);
        } catch (IllegalArgumentException badHash) {
            return false; // a row with a broken hash can never be logged into
        }
    }

    /** The column holds 45 characters, enough for any IPv6 address. */
    private static String shorten(String ipAddress) {
        if (ipAddress == null || ipAddress.isEmpty()) {
            return "unknown";
        }
        return ipAddress.length() > 45 ? ipAddress.substring(0, 45) : ipAddress;
    }
}
