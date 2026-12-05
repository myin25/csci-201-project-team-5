package edu.usc.team5.testing;

import edu.usc.team5.dao.InsufficientFundsException;
import edu.usc.team5.dao.LoginAttemptDAO;
import edu.usc.team5.dao.NotificationDAO;
import edu.usc.team5.dao.PasswordResetDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.Notification;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.User;
import edu.usc.team5.service.EmailService;
import edu.usc.team5.util.Clock;
import org.mindrot.jbcrypt.BCrypt;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The "fake database" and "fake email service" the Testing Plan calls for: in-memory stand-ins
 * for the DAOs and the email sender, so the service and servlet tests run without a database.
 * Each one keeps its rows in a list or map and overrides only the methods the services call.
 * The real SQL is covered by AccountDaoIntegrationTest.
 */
public final class Fakes {

    private Fakes() {}

    /** Users kept in a map. */
    public static class FakeUserDAO extends UserDAO {
        private final Map<Integer, User> users = new LinkedHashMap<>();
        private final Map<Integer, BigDecimal> held = new LinkedHashMap<>();
        /** Set to make the next call fail the way a broken database would. */
        public boolean failing;

        /** Adds a verified user whose email is username@usc.edu and returns the id. */
        public int add(String username, String password, String balance) {
            int id = users.size() + 1;
            users.put(id, new User(id, username, username + "@usc.edu",
                BCrypt.hashpw(password, BCrypt.gensalt(4)), "Test", "User", null, true, User.Role.USER,
                new BigDecimal(balance), null, Instant.parse("2026-11-01T00:00:00Z")));
            return id;
        }

        /** Pretends this user is the highest bidder on active listings worth {@code amount}. */
        public void hold(int userId, String amount) {
            held.put(userId, new BigDecimal(amount));
        }

        public User get(int userId) {
            return users.get(userId);
        }

        private void check() throws SQLException {
            if (failing) {
                throw new SQLException("database is down");
            }
        }

        private boolean replace(int userId, java.util.function.UnaryOperator<User> change) throws SQLException {
            check();
            User old = users.get(userId);
            if (old == null) {
                return false;
            }
            users.put(userId, change.apply(old));
            return true;
        }

        private static User copy(User u, String username, String hash, String picture, BigDecimal balance) {
            return new User(u.userId(), username, u.email(), hash, u.firstName(), u.lastName(),
                picture, u.verified(), u.role(), balance, u.lastLogin(), u.createdAt());
        }

        @Override
        public Optional<User> findById(long id) throws SQLException {
            check();
            return Optional.ofNullable(users.get((int) id));
        }

        @Override
        public Optional<User> findByUsername(String username) throws SQLException {
            check();
            for (User user : users.values()) {
                if (user.username().equalsIgnoreCase(username)) { // same as the real LOWER() lookup
                    return Optional.of(user);
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<User> findByEmail(String email) throws SQLException {
            check();
            for (User user : users.values()) {
                if (user.email().equalsIgnoreCase(email)) {
                    return Optional.of(user);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean updateUsername(int userId, String username) throws SQLException {
            return replace(userId, u -> copy(u, username, u.passwordHash(), u.profilePicUrl(), u.balance()));
        }

        @Override
        public boolean updateProfilePicture(int userId, String dataUrl) throws SQLException {
            return replace(userId, u -> copy(u, u.username(), u.passwordHash(), dataUrl, u.balance()));
        }

        @Override
        public boolean updatePasswordHash(int userId, String hash) throws SQLException {
            return replace(userId, u -> copy(u, u.username(), hash, u.profilePicUrl(), u.balance()));
        }

        @Override
        public boolean updateLastLogin(int userId, Instant when) throws SQLException {
            return replace(userId, u -> new User(u.userId(), u.username(), u.email(), u.passwordHash(),
                u.firstName(), u.lastName(), u.profilePicUrl(), u.verified(), u.role(), u.balance(),
                when, u.createdAt()));
        }

        @Override
        public BigDecimal getHeldAmount(int userId) throws SQLException {
            check();
            return held.getOrDefault(userId, new BigDecimal("0.00"));
        }

        @Override
        public Optional<BigDecimal> addFunds(int userId, BigDecimal amount, BigDecimal cap) throws SQLException {
            check();
            User user = users.get(userId);
            if (user == null || user.balance().add(amount).compareTo(cap) > 0) {
                return Optional.empty();
            }
            return Optional.of(changeFunds(userId, amount));
        }

        private BigDecimal changeFunds(int userId, BigDecimal amount) throws SQLException {
            replace(userId, u -> copy(u, u.username(), u.passwordHash(), u.profilePicUrl(),
                u.balance().add(amount)));
            return users.get(userId).balance();
        }

        @Override
        public BigDecimal withdrawFunds(int userId, BigDecimal amount) throws SQLException {
            BigDecimal available = users.get(userId).balance().subtract(getHeldAmount(userId));
            if (amount.compareTo(available) > 0) {
                throw new InsufficientFundsException(available);
            }
            return changeFunds(userId, amount.negate());
        }
    }

    /** Notifications kept in a list, oldest first. */
    /** Login attempts kept in a list, oldest first. */
    public static class FakeLoginAttemptDAO extends LoginAttemptDAO {
        public record Attempt(String username, String ipAddress, boolean success, Instant when) {}

        public final List<Attempt> rows = new ArrayList<>();

        @Override
        public void record(String username, String ipAddress, boolean success, Instant when) {
            rows.add(new Attempt(username, ipAddress, success, when));
        }

        @Override
        public Optional<Instant> lastSuccessSince(String username, Instant since) {
            return rows.stream()
                .filter(a -> a.username().equals(username) && a.success() && !a.when().isBefore(since))
                .map(Attempt::when)
                .max(Instant::compareTo);
        }

        @Override
        public List<Instant> recentFailures(String username, Instant since, int limit) {
            return rows.stream()
                .filter(a -> a.username().equals(username) && !a.success() && a.when().isAfter(since))
                .map(Attempt::when)
                .sorted(java.util.Comparator.reverseOrder())
                .limit(limit)
                .toList();
        }

        @Override
        public int deleteOlderThan(Instant cutoff) {
            int before = rows.size();
            rows.removeIf(a -> a.when().isBefore(cutoff));
            return before - rows.size();
        }
    }

    public static class FakeNotificationDAO extends NotificationDAO {
        private final List<Notification> rows = new ArrayList<>();
        /** Set to make every call fail the way a broken database would. */
        public boolean failing;
        /**
         * Set to act like a transaction that rolled back: rows saved with a Connection are
         * handed back to the caller but never become visible to anyone else.
         */
        public boolean rollingBack;

        private void check() throws SQLException {
            if (failing) {
                throw new SQLException("database is down");
            }
        }

        /** This user's notifications, newest first. */
        private List<Notification> newestFirst(int userId, boolean unreadOnly) {
            List<Notification> result = new ArrayList<>();
            for (int i = rows.size() - 1; i >= 0; i--) {
                Notification n = rows.get(i);
                if (n.userId() == userId && !(unreadOnly && n.read())) {
                    result.add(n);
                }
            }
            return result;
        }

        @Override
        public Notification create(int userId, NotificationType type, Integer listingId, String message)
                throws SQLException {
            check();
            Notification n = new Notification(rows.size() + 1, userId, listingId, type, message, false, Clock.now());
            rows.add(n);
            return n;
        }

        @Override
        public Notification create(Connection conn, int userId, NotificationType type, Integer listingId,
                                   String message) throws SQLException {
            if (rollingBack) {
                check();
                return new Notification(999, userId, listingId, type, message, false, Clock.now());
            }
            return create(userId, type, listingId, message);
        }

        @Override
        public Optional<Notification> findById(long id) throws SQLException {
            check();
            for (Notification n : rows) {
                if (n.notificationId() == id) {
                    return Optional.of(n);
                }
            }
            return Optional.empty();
        }

        @Override
        public List<Notification> findUnread(int userId) throws SQLException {
            check();
            return newestFirst(userId, true);
        }

        @Override
        public List<Notification> findRecent(int userId, int limit) throws SQLException {
            check();
            List<Notification> all = newestFirst(userId, false);
            return all.subList(0, Math.min(limit, all.size()));
        }

        @Override
        public int countUnread(int userId) throws SQLException {
            return findUnread(userId).size();
        }

        @Override
        public boolean markRead(long notificationId, int userId) throws SQLException {
            check();
            for (int i = 0; i < rows.size(); i++) {
                Notification n = rows.get(i);
                if (n.notificationId() == notificationId && n.userId() == userId) {
                    rows.set(i, new Notification(n.notificationId(), n.userId(), n.listingId(), n.type(),
                        n.message(), true, n.createdAt()));
                    return true;
                }
            }
            return false;
        }

        @Override
        public int markAllRead(int userId) throws SQLException {
            int changed = 0;
            for (Notification n : findUnread(userId)) {
                markRead(n.notificationId(), userId);
                changed++;
            }
            return changed;
        }
    }

    /** Reset codes kept in a list. */
    public static class FakePasswordResetDAO extends PasswordResetDAO {
        private final List<ResetCode> unused = new ArrayList<>();
        private int nextId = 1;
        /** How many guesses were let through to be checked. */
        public int attemptsGranted;

        @Override
        public void replaceCode(String email, int userId, String tokenHash, Instant expiresAt) {
            unused.removeIf(c -> c.email().equals(email));
            unused.add(new ResetCode(nextId++, email, tokenHash, 0, expiresAt));
        }

        @Override
        public synchronized Optional<ResetCode> findUnused(String email) {
            for (ResetCode code : unused) {
                if (code.email().equals(email)) {
                    return Optional.of(code);
                }
            }
            return Optional.empty();
        }

        /** Same rule as the real UPDATE: one at a time, and only while guesses are left. */
        @Override
        public synchronized boolean useAttempt(int verificationId, int maxAttempts) {
            for (int i = 0; i < unused.size(); i++) {
                ResetCode c = unused.get(i);
                if (c.verificationId() == verificationId && c.attempts() < maxAttempts) {
                    unused.set(i, new ResetCode(c.verificationId(), c.email(), c.tokenHash(),
                        c.attempts() + 1, c.expiresAt()));
                    attemptsGranted++;
                    return true;
                }
            }
            return false;
        }

        @Override
        public synchronized void markUsed(int verificationId, Instant when) {
            unused.removeIf(c -> c.verificationId() == verificationId);
        }
    }

    /** Collects emails instead of sending them. */
    public static class FakeEmailService extends EmailService {
        public final List<String> recipients = new ArrayList<>();
        public final List<String> bodies = new ArrayList<>();
        public boolean failing;

        @Override
        public void send(String toAddress, String subject, String body) throws jakarta.mail.MessagingException {
            if (failing) {
                throw new jakarta.mail.MessagingException("SMTP is down");
            }
            recipients.add(toAddress);
            bodies.add(body);
        }

        /** The 6-digit code in the most recent email. */
        public String lastCode() {
            Matcher m = Pattern.compile("\\b(\\d{6})\\b").matcher(bodies.get(bodies.size() - 1));
            if (!m.find()) {
                throw new IllegalStateException("No code in the last email");
            }
            return m.group(1);
        }
    }
}
