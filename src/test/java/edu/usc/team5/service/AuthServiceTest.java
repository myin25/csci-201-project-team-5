package edu.usc.team5.service;

import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.testing.Fakes.FakeLoginAttemptDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

    private static final Instant NOON = Instant.parse("2026-11-29T12:00:00Z");
    private static final String PASSWORD = "Trojans2026!";
    private static final String IP = "127.0.0.1";

    private FakeUserDAO users;
    private FakeLoginAttemptDAO attempts;
    private AuthService auth;
    private int tommy;

    @BeforeEach
    void setUp() {
        Clock.setFixed(NOON);
        users = new FakeUserDAO();
        attempts = new FakeLoginAttemptDAO();
        auth = new AuthService(users, attempts);
        tommy = users.add("tommy", PASSWORD, "1000.00");
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    private ApiException loginFails(String username, String password) {
        return assertThrows(ApiException.class, () -> auth.login(username, password, IP));
    }

    private void failTimes(int times) {
        for (int i = 0; i < times; i++) {
            loginFails("tommy", "wrong-password");
        }
    }

    @Test
    void rightPasswordReturnsTheUserAndRecordsTheLogin() throws SQLException {
        User user = auth.login("tommy", PASSWORD, IP);

        assertEquals(tommy, user.userId());
        assertEquals(NOON, users.get(tommy).lastLogin());
        assertEquals(1, attempts.rows.size());
        assertTrue(attempts.rows.get(0).success());
        assertEquals(IP, attempts.rows.get(0).ipAddress());
    }

    @Test
    void spacesAroundTheUsernameAreIgnored() throws SQLException {
        assertEquals(tommy, auth.login("  tommy ", PASSWORD, IP).userId());
    }

    @Test
    void wrongPasswordAndUnknownUserGetTheSameAnswer() {
        ApiException wrongPassword = loginFails("tommy", "not-it");
        ApiException unknownUser = loginFails("nobody", PASSWORD);

        assertEquals(401, wrongPassword.getStatus());
        assertEquals(401, unknownUser.getStatus());
        assertEquals(wrongPassword.getMessage(), unknownUser.getMessage());
        assertEquals("Invalid username or password", unknownUser.getMessage());
        assertEquals(2, attempts.rows.size());
        assertFalse(attempts.rows.get(0).success());
        assertEquals(null, users.get(tommy).lastLogin());
    }

    @Test
    void emptyFieldsAreA400() {
        assertEquals(400, loginFails("", PASSWORD).getStatus());
        assertEquals(400, loginFails("tommy", "").getStatus());
        assertEquals(400, loginFails(null, null).getStatus());
        assertTrue(attempts.rows.isEmpty());
    }

    @Test
    void aUsernameNoAccountCouldHaveIsRejectedWithoutRecording() {
        assertEquals(401, loginFails("x", PASSWORD).getStatus());
        assertEquals(401, loginFails("tommy'; DROP TABLE Users;--", PASSWORD).getStatus());
        assertTrue(attempts.rows.isEmpty());
    }

    @Test
    void sixthTryAfterFiveFailuresIsLockedEvenWithTheRightPassword() {
        failTimes(5);

        ApiException locked = loginFails("tommy", PASSWORD);

        assertEquals(429, locked.getStatus());
        assertEquals("Too many failed attempts. Try again in 10 minutes.", locked.getMessage());
        assertEquals(5, attempts.rows.size(), "tries while locked are not recorded");
    }

    @Test
    void fourFailuresDoNotLock() throws SQLException {
        failTimes(4);
        assertEquals(tommy, auth.login("tommy", PASSWORD, IP).userId());
    }

    @Test
    void lockLiftsTenMinutesAfterTheOldestOfTheFiveFailures() throws SQLException {
        failTimes(1);
        Clock.advance(Duration.ofMinutes(4));
        failTimes(4);

        Clock.advance(Duration.ofMinutes(3));
        assertEquals("Too many failed attempts. Try again in 3 minutes.",
            loginFails("tommy", PASSWORD).getMessage());

        Clock.advance(Duration.ofMinutes(3).plusSeconds(1));
        assertEquals(tommy, auth.login("tommy", PASSWORD, IP).userId());
    }

    @Test
    void aSuccessfulLoginStartsTheCountOver() throws SQLException {
        failTimes(4);
        Clock.advance(Duration.ofSeconds(1));
        auth.login("tommy", PASSWORD, IP);
        Clock.advance(Duration.ofSeconds(1));
        failTimes(4);

        assertEquals(tommy, auth.login("tommy", PASSWORD, IP).userId());
    }

    @Test
    void changingTheCapitalizationDoesNotGetFreshTries() {
        failTimes(3);
        loginFails("TOMMY", "wrong-password");
        loginFails("Tommy", "wrong-password");

        assertEquals(429, loginFails("tommy", PASSWORD).getStatus());
    }

    @Test
    void oneLockedUsernameDoesNotLockAnother() throws SQLException {
        int hecuba = users.add("hecuba", PASSWORD, "1000.00");
        failTimes(5);

        assertEquals(hecuba, auth.login("hecuba", PASSWORD, IP).userId());
    }

    @Test
    void aBrokenStoredHashJustFails() throws SQLException {
        users.updatePasswordHash(tommy, "not-a-bcrypt-hash");
        assertEquals(401, loginFails("tommy", PASSWORD).getStatus());
    }
}
