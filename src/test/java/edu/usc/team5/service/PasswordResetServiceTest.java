package edu.usc.team5.service;

import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.testing.Fakes.FakeEmailService;
import edu.usc.team5.testing.Fakes.FakePasswordResetDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordResetServiceTest {

    private static final Instant NOON = Instant.parse("2026-11-28T12:00:00Z");

    private FakeUserDAO users;
    private FakePasswordResetDAO codes;
    private FakeEmailService email;
    private PasswordResetService service;
    private int tommy;

    @BeforeEach
    void setUp() {
        Clock.setFixed(NOON);
        users = new FakeUserDAO();
        codes = new FakePasswordResetDAO();
        email = new FakeEmailService();
        service = new PasswordResetService(users, codes, email);
        tommy = users.add("tommy", "OldPassword1", "0.00");
    }

    @AfterEach
    void tearDown() {
        Clock.reset();
    }

    private String wrongCode() {
        return email.lastCode().equals("000000") ? "000001" : "000000";
    }

    private boolean passwordIs(String password) {
        return BCrypt.checkpw(password, users.get(tommy).passwordHash());
    }

    private void confirmFails(String emailAddress, String code) {
        assertThrows(ApiException.class,
            () -> service.confirmReset(emailAddress, code, "NewPassword2", "NewPassword2"));
    }

    @Test
    void fullResetChangesThePassword() throws Exception {
        service.requestReset("tommy@usc.edu");
        assertEquals(List.of("tommy@usc.edu"), email.recipients);

        service.confirmReset("tommy@usc.edu", email.lastCode(), "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
        assertFalse(passwordIs("OldPassword1"));
    }

    @Test
    void emailIsMatchedWithoutCaringAboutCaseOrSpaces() throws Exception {
        service.requestReset("  Tommy@USC.edu ");
        service.confirmReset("TOMMY@usc.edu", " " + email.lastCode() + " ", "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void theCodeIsStoredAsA64CharacterHashNotAsPlainText() throws Exception {
        service.requestReset("tommy@usc.edu");
        String stored = codes.findUnused("tommy@usc.edu").orElseThrow().tokenHash();
        assertNotEquals(email.lastCode(), stored);
        assertEquals(64, stored.length()); // EmailVerifications.token_hash CHAR(64)
        assertEquals(PasswordResetService.hash(email.lastCode()), stored);
    }

    @Test
    void unknownEmailSendsNothingAndDoesNotFail() throws Exception {
        service.requestReset("nobody@usc.edu");
        service.requestReset("");
        service.requestReset(null);
        assertTrue(email.recipients.isEmpty());
    }

    @Test
    void wrongCodeIsRejectedAndPasswordIsUnchanged() throws Exception {
        service.requestReset("tommy@usc.edu");
        confirmFails("tommy@usc.edu", wrongCode());
        assertTrue(passwordIs("OldPassword1"));
    }

    @Test
    void codeCannotBeUsedTwice() throws Exception {
        service.requestReset("tommy@usc.edu");
        String code = email.lastCode();
        service.confirmReset("tommy@usc.edu", code, "NewPassword2", "NewPassword2");
        assertThrows(ApiException.class,
            () -> service.confirmReset("tommy@usc.edu", code, "Hacked12345", "Hacked12345"));
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void codeWorksJustBeforeTenMinutesAndNotAtTenMinutes() throws Exception {
        service.requestReset("tommy@usc.edu");
        String first = email.lastCode();
        Clock.advance(PasswordResetService.CODE_LIFETIME); // exactly 10:00 later: expired
        confirmFails("tommy@usc.edu", first);
        assertTrue(passwordIs("OldPassword1"));
        assertTrue(codes.findUnused("tommy@usc.edu").isEmpty()); // the expired code is retired

        service.requestReset("tommy@usc.edu");
        Clock.advance(PasswordResetService.CODE_LIFETIME.minusSeconds(1)); // 9:59 after the second code
        service.confirmReset("tommy@usc.edu", email.lastCode(), "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void fiveWrongGuessesCancelTheCodeEvenForTheRightGuess() throws Exception {
        service.requestReset("tommy@usc.edu");
        String code = email.lastCode();
        for (int i = 0; i < PasswordResetService.MAX_ATTEMPTS; i++) {
            confirmFails("tommy@usc.edu", wrongCode());
        }
        confirmFails("tommy@usc.edu", code);
        assertTrue(passwordIs("OldPassword1"));
    }

    @Test
    void fourWrongGuessesStillLeaveTheCodeUsable() throws Exception {
        service.requestReset("tommy@usc.edu");
        String code = email.lastCode();
        for (int i = 0; i < PasswordResetService.MAX_ATTEMPTS - 1; i++) {
            confirmFails("tommy@usc.edu", wrongCode());
        }
        service.confirmReset("tommy@usc.edu", code, "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void manyGuessesSentAtOnceStillOnlyGetFiveChecks() throws Exception {
        service.requestReset("tommy@usc.edu");
        String wrong = wrongCode();
        int guessers = 200;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < guessers; i++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    service.confirmReset("tommy@usc.edu", wrong, "NewPassword2", "NewPassword2");
                } catch (Exception expected) {
                    // every guess is wrong, so every call fails
                }
            });
            threads.add(t);
            t.start();
        }
        start.countDown(); // release all 200 guesses at the same moment
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(PasswordResetService.MAX_ATTEMPTS, codes.attemptsGranted);
        assertTrue(passwordIs("OldPassword1"));
    }

    @Test
    void requestingAgainReplacesTheOldCode() throws Exception {
        service.requestReset("tommy@usc.edu");
        String first = email.lastCode();
        Clock.advance(Duration.ofMinutes(2));
        service.requestReset("tommy@usc.edu");
        String second = email.lastCode();
        assertEquals(2, email.recipients.size());
        if (!first.equals(second)) {
            confirmFails("tommy@usc.edu", first);
        }
        service.confirmReset("tommy@usc.edu", second, "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void aSecondRequestWithinAMinuteDoesNotSendAnotherEmail() throws Exception {
        service.requestReset("tommy@usc.edu");
        Clock.advance(Duration.ofSeconds(59));
        service.requestReset("tommy@usc.edu");
        assertEquals(1, email.recipients.size());
        Clock.advance(Duration.ofSeconds(1));
        service.requestReset("tommy@usc.edu");
        assertEquals(2, email.recipients.size());
    }

    @Test
    void unknownEmailAndWrongCodeGiveTheSameError() throws Exception {
        service.requestReset("tommy@usc.edu");
        ApiException wrongCode = assertThrows(ApiException.class,
            () -> service.confirmReset("tommy@usc.edu", wrongCode(), "NewPassword2", "NewPassword2"));
        ApiException unknownEmail = assertThrows(ApiException.class,
            () -> service.confirmReset("nobody@usc.edu", "123456", "NewPassword2", "NewPassword2"));
        assertEquals(wrongCode.getMessage(), unknownEmail.getMessage());
        assertEquals(wrongCode.getStatus(), unknownEmail.getStatus());
    }

    @Test
    void anotherUsersCodeDoesNotWorkOnMyAccount() throws Exception {
        // Testing Plan, Users.resetPassword: "a token belonging to a different user"
        users.add("dmitrii", "DmitriiPass1", "0.00");
        service.requestReset("tommy@usc.edu");
        service.requestReset("dmitrii@usc.edu");
        String dmitriisCode = email.lastCode();
        String tommysCode = PasswordResetService.hash(dmitriisCode)
            .equals(codes.findUnused("tommy@usc.edu").orElseThrow().tokenHash()) ? null : dmitriisCode;
        if (tommysCode != null) { // skip the 1-in-a-million case where both got the same code
            confirmFails("tommy@usc.edu", dmitriisCode);
            assertTrue(passwordIs("OldPassword1"));
        }
    }

    @Test
    void missingEmailOrCodeIsRejectedCleanly() throws Exception {
        service.requestReset("tommy@usc.edu");
        confirmFails(null, email.lastCode());
        confirmFails("tommy@usc.edu", null);
        assertTrue(passwordIs("OldPassword1"));
    }

    @Test
    void weakOrMismatchedNewPasswordIsRejectedWithoutUsingUpAnAttempt() throws Exception {
        service.requestReset("tommy@usc.edu");
        String code = email.lastCode();
        assertThrows(ApiException.class, () -> service.confirmReset("tommy@usc.edu", code, "short", "short"));
        assertThrows(ApiException.class,
            () -> service.confirmReset("tommy@usc.edu", code, "NewPassword2", "Different22"));
        assertEquals(0, codes.findUnused("tommy@usc.edu").orElseThrow().attempts());
        service.confirmReset("tommy@usc.edu", code, "NewPassword2", "NewPassword2");
        assertTrue(passwordIs("NewPassword2"));
    }

    @Test
    void emailFailureIsNotShownToTheCaller() throws Exception {
        email.failing = true;
        service.requestReset("tommy@usc.edu"); // must not throw
        assertTrue(email.recipients.isEmpty());
    }
}
