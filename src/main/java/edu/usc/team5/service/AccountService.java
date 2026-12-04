package edu.usc.team5.service;

import edu.usc.team5.dao.InsufficientFundsException;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Validator;
import org.mindrot.jbcrypt.BCrypt;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Rules for the account page: profile, password, and adding or withdrawing funds. */
public class AccountService {

    /** Most a balance may hold. Well under what the DECIMAL(10,2) column can store. */
    public static final BigDecimal MAX_BALANCE = new BigDecimal("1000000.00");

    private final UserDAO userDao;

    public AccountService() {
        this(new UserDAO());
    }

    public AccountService(UserDAO userDao) {
        this.userDao = userDao;
    }

    /** What the account page shows. Never includes the password hash. */
    public Map<String, Object> getProfile(int userId) throws SQLException {
        User user = requireUser(userId);
        BigDecimal held = userDao.getHeldAmount(userId);
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("userId", user.userId());
        profile.put("username", user.username());
        profile.put("email", user.email());
        profile.put("verified", user.verified());
        profile.put("firstName", user.firstName());
        profile.put("lastName", user.lastName());
        profile.put("role", user.role().name());
        profile.put("profilePicUrl", user.profilePicUrl());
        profile.put("balance", user.balance());
        profile.put("heldForBids", held);
        profile.put("availableBalance", user.balance().subtract(held).max(BigDecimal.ZERO));
        return profile;
    }

    public void changeUsername(int userId, String newUsername) throws SQLException {
        String username = newUsername == null ? null : newUsername.trim();
        if (!Validator.isValidUsername(username)) {
            throw new ApiException(400, "Username must be 3 to 30 letters, numbers or underscores");
        }
        boolean takenBySomeoneElse = userDao.findByUsername(username)
            .map(existing -> existing.userId() != userId)
            .orElse(false);
        if (takenBySomeoneElse) {
            throw new ApiException(409, "That username is already taken");
        }
        try {
            if (!userDao.updateUsername(userId, username)) {
                throw new ApiException(404, "Account not found");
            }
        } catch (SQLException e) {
            // Someone else took the name between the check above and the update
            if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                throw new ApiException(409, "That username is already taken");
            }
            throw e;
        }
    }

    /** dataUrl is a small base64 image, or null or empty to remove the picture. */
    public void changeProfilePicture(int userId, String dataUrl) throws SQLException {
        String value = (dataUrl == null || dataUrl.isEmpty()) ? null : dataUrl;
        if (value != null && !Validator.isValidProfilePicture(value)) {
            throw new ApiException(400, "Profile picture must be a small PNG, JPEG or WebP image");
        }
        if (!userDao.updateProfilePicture(userId, value)) {
            throw new ApiException(404, "Account not found");
        }
    }

    public void changePassword(int userId, String currentPassword, String newPassword, String confirmPassword)
            throws SQLException {
        User user = requireUser(userId);
        if (currentPassword == null || !passwordMatches(currentPassword, user.passwordHash())) {
            throw new ApiException(400, "Current password is incorrect");
        }
        if (!Validator.isValidPassword(newPassword)) {
            throw new ApiException(400, "New password must be at least "
                + Validator.MIN_PASSWORD_LENGTH + " characters");
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new ApiException(400, "New passwords do not match");
        }
        if (newPassword.equals(currentPassword)) {
            throw new ApiException(400, "New password must be different from the current one");
        }
        userDao.updatePasswordHash(userId, BCrypt.hashpw(newPassword, BCrypt.gensalt()));
    }

    /** Payments are simulated, so this just raises the balance. Returns the new balance. */
    public BigDecimal addFunds(int userId, BigDecimal amount) throws SQLException {
        requireValidAmount(amount);
        User user = requireUser(userId);
        if (user.balance().add(amount).compareTo(MAX_BALANCE) > 0) {
            throw new ApiException(400, "A balance cannot go above $" + MAX_BALANCE.toPlainString());
        }
        return userDao.addFunds(userId, amount);
    }

    /** Returns the new balance. Money held for auctions the user is winning cannot be withdrawn. */
    public BigDecimal withdrawFunds(int userId, BigDecimal amount) throws SQLException {
        requireValidAmount(amount);
        requireUser(userId);
        try {
            return userDao.withdrawFunds(userId, amount);
        } catch (InsufficientFundsException e) {
            throw new ApiException(400, "You can withdraw at most $" + e.getAvailable().toPlainString()
                + ". The rest is held for auctions you are currently winning.");
        }
    }

    private static void requireValidAmount(BigDecimal amount) {
        if (!Validator.isValidPrice(amount)) {
            throw new ApiException(400, "Enter an amount between $0.01 and $"
                + Validator.MAX_PRICE.toPlainString() + " with at most 2 decimal places");
        }
    }

    private User requireUser(int userId) throws SQLException {
        return userDao.findById(userId).orElseThrow(() -> new ApiException(404, "Account not found"));
    }

    /** BCrypt.checkpw throws on a hash it cannot read; treat that as "wrong password". */
    private static boolean passwordMatches(String password, String hash) {
        try {
            return hash != null && BCrypt.checkpw(password, hash);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
