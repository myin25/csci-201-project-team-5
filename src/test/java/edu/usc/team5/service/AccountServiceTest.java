package edu.usc.team5.service;

import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import edu.usc.team5.util.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mindrot.jbcrypt.BCrypt;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountServiceTest {

    private FakeUserDAO users;
    private AccountService service;
    private int tommy;

    @BeforeEach
    void setUp() {
        users = new FakeUserDAO();
        service = new AccountService(users);
        tommy = users.add("tommy", "Password1", "100.00");
    }

    private static ApiException rejected(Executable action) {
        return assertThrows(ApiException.class, action);
    }

    // ---------- profile ----------

    @Test
    void profileHasAccountFieldsButNeverThePasswordHash() throws Exception {
        Map<String, Object> profile = service.getProfile(tommy);
        assertEquals("tommy", profile.get("username"));
        assertEquals("tommy@usc.edu", profile.get("email"));
        assertEquals(new BigDecimal("100.00"), profile.get("balance"));
        assertFalse(Json.toJson(profile).contains("$2a$"));
        assertFalse(Json.toJson(profile).toLowerCase().contains("hash"));
    }

    @Test
    void availableBalanceIsBalanceMinusMoneyHeldForWinningBids() throws Exception {
        users.hold(tommy, "60.00");
        Map<String, Object> profile = service.getProfile(tommy);
        assertEquals(new BigDecimal("60.00"), profile.get("heldForBids"));
        assertEquals(new BigDecimal("40.00"), profile.get("availableBalance"));
    }

    @Test
    void profileOfUnknownUserIs404() {
        assertEquals(404, rejected(() -> service.getProfile(9999)).getStatus());
    }

    // ---------- username ----------

    @Test
    void changeUsernameTrimsAndSaves() throws Exception {
        service.changeUsername(tommy, "  tommy_w  ");
        assertEquals("tommy_w", users.get(tommy).username());
    }

    @Test
    void changeUsernameRejectsBadNames() {
        assertEquals(400, rejected(() -> service.changeUsername(tommy, "ab")).getStatus());
        assertEquals(400, rejected(() -> service.changeUsername(tommy, "has space")).getStatus());
        assertEquals(400, rejected(() -> service.changeUsername(tommy, "a".repeat(31))).getStatus());
        assertEquals(400, rejected(() -> service.changeUsername(tommy, "<script>")).getStatus());
        assertEquals(400, rejected(() -> service.changeUsername(tommy, null)).getStatus());
        assertEquals("tommy", users.get(tommy).username());
    }

    @Test
    void changeUsernameToSomeoneElsesNameIs409() {
        users.add("dmitrii", "Password1", "0.00");
        assertEquals(409, rejected(() -> service.changeUsername(tommy, "dmitrii")).getStatus());
        assertEquals("tommy", users.get(tommy).username());
    }

    @Test
    void someoneElsesNameInDifferentCaseIsStillTaken() {
        users.add("dmitrii", "Password1", "0.00");
        assertEquals(409, rejected(() -> service.changeUsername(tommy, "Dmitrii")).getStatus());
        assertEquals("tommy", users.get(tommy).username());
    }

    @Test
    void changingOnlyTheCaseOfYourOwnNameIsAllowed() throws Exception {
        service.changeUsername(tommy, "Tommy");
        assertEquals("Tommy", users.get(tommy).username());
    }

    @Test
    void changeUsernameToYourOwnCurrentNameIsAllowed() throws Exception {
        service.changeUsername(tommy, "tommy");
        assertEquals("tommy", users.get(tommy).username());
    }

    @Test
    void aNameTakenBetweenTheCheckAndTheUpdateIsStill409() {
        // White box: the UNIQUE constraint fires inside updateUsername (SQLState 23xxx)
        FakeUserDAO racing = new FakeUserDAO() {
            @Override
            public boolean updateUsername(int userId, String username) throws SQLException {
                throw new SQLException("Duplicate entry", "23000");
            }
        };
        int id = racing.add("tommy", "Password1", "0.00");
        assertEquals(409, rejected(() -> new AccountService(racing).changeUsername(id, "taken_now")).getStatus());
    }

    // ---------- password ----------

    @Test
    void changePasswordStoresANewBcryptHash() throws Exception {
        service.changePassword(tommy, "Password1", "NewPassword2", "NewPassword2");
        String hash = users.get(tommy).passwordHash();
        assertTrue(BCrypt.checkpw("NewPassword2", hash));
        assertFalse(BCrypt.checkpw("Password1", hash));
        assertEquals(60, hash.length()); // fits Users.password_hash CHAR(60)
    }

    @Test
    void changePasswordRejectsWrongCurrentPassword() {
        assertEquals("Current password is incorrect", rejected(() ->
            service.changePassword(tommy, "WrongPassword", "NewPassword2", "NewPassword2")).getMessage());
        assertEquals(400, rejected(() ->
            service.changePassword(tommy, null, "NewPassword2", "NewPassword2")).getStatus());
        assertTrue(BCrypt.checkpw("Password1", users.get(tommy).passwordHash()));
    }

    @Test
    void changePasswordRejectsShortMismatchedOrUnchangedPasswords() {
        assertEquals("New password must be at least 8 characters",
            rejected(() -> service.changePassword(tommy, "Password1", "short", "short")).getMessage());
        assertEquals("New passwords do not match",
            rejected(() -> service.changePassword(tommy, "Password1", "NewPassword2", "NewPassword3")).getMessage());
        assertEquals("New password must be different from the current one",
            rejected(() -> service.changePassword(tommy, "Password1", "Password1", "Password1")).getMessage());
        assertTrue(BCrypt.checkpw("Password1", users.get(tommy).passwordHash()));
    }

    // ---------- picture ----------

    @Test
    void changeProfilePictureSavesAValidImageAndClearsOnEmpty() throws Exception {
        service.changeProfilePicture(tommy, "data:image/jpeg;base64,/9j/4AAQ");
        assertEquals("data:image/jpeg;base64,/9j/4AAQ", users.get(tommy).profilePicUrl());
        service.changeProfilePicture(tommy, "");
        assertNull(users.get(tommy).profilePicUrl());
    }

    @Test
    void changeProfilePictureRejectsAnythingThatIsNotASmallImage() {
        assertEquals(400, rejected(() -> service.changeProfilePicture(tommy, "javascript:alert(1)")).getStatus());
        assertEquals(400, rejected(() ->
            service.changeProfilePicture(tommy, "data:image/svg+xml;base64,PHN2Zz4=")).getStatus());
        assertNull(users.get(tommy).profilePicUrl());
    }

    // ---------- funds ----------

    @Test
    void addAndWithdrawFundsReturnTheNewBalance() throws Exception {
        assertEquals(new BigDecimal("150.00"), service.addFunds(tommy, new BigDecimal("50.00")));
        assertEquals(new BigDecimal("120.00"), service.withdrawFunds(tommy, new BigDecimal("30.00")));
    }

    @Test
    void fundsRejectZeroNegativeHugeAndFractionsOfACent() {
        assertEquals(400, rejected(() -> service.addFunds(tommy, BigDecimal.ZERO)).getStatus());
        assertEquals(400, rejected(() -> service.addFunds(tommy, new BigDecimal("-10"))).getStatus());
        assertEquals(400, rejected(() -> service.addFunds(tommy, new BigDecimal("10000.01"))).getStatus());
        assertEquals(400, rejected(() -> service.addFunds(tommy, null)).getStatus());
        assertEquals(400, rejected(() -> service.withdrawFunds(tommy, new BigDecimal("0.001"))).getStatus());
        // A negative withdrawal must not work as a free deposit
        assertEquals(400, rejected(() -> service.withdrawFunds(tommy, new BigDecimal("-50"))).getStatus());
        assertEquals(new BigDecimal("100.00"), users.get(tommy).balance());
    }

    @Test
    void withdrawingMoreThanIsAvailableSaysHowMuchIs() {
        users.hold(tommy, "60.00");
        ApiException e = rejected(() -> service.withdrawFunds(tommy, new BigDecimal("40.01")));
        assertEquals(400, e.getStatus());
        assertTrue(e.getMessage().contains("$40.00"));
        assertEquals(new BigDecimal("100.00"), users.get(tommy).balance());
    }

    @Test
    void balanceCannotBeFilledPastTheCap() throws Exception {
        int rich = users.add("rich", "Password1", "995000.00");
        service.addFunds(rich, new BigDecimal("5000.00")); // exactly the cap is fine
        assertEquals(400, rejected(() -> service.addFunds(rich, new BigDecimal("0.01"))).getStatus());
    }
}
