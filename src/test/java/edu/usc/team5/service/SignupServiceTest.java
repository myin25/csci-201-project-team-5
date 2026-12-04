package edu.usc.team5.service;

import edu.usc.team5.dao.PasswordResetDAO.ResetCode;
import edu.usc.team5.dao.SignupDAO;
import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.util.Clock;
import org.junit.jupiter.api.*;
import org.mindrot.jbcrypt.BCrypt;
import org.mockito.ArgumentCaptor;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SignupServiceTest {
    UserDAO users; SignupDAO codes; EmailService email; SignupService service;
    Instant now = Instant.parse("2026-12-03T06:00:00Z");
    User user;
    @BeforeEach void setup() throws Exception {
        Clock.setFixed(now);
        users = mock(UserDAO.class); codes = mock(SignupDAO.class); email = mock(EmailService.class);
        service = new SignupService(users, codes, email);
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());
        when(users.findByUsername(anyString())).thenReturn(Optional.empty());
        when(codes.findUnused(anyString())).thenReturn(Optional.empty());
        when(codes.useAttempt(anyInt(), anyInt())).thenReturn(true);
        user = new User(9,"adam","adam@usc.edu","hash","Adam","Botros",null,true,
            User.Role.USER,new BigDecimal("1000.00"),now,now);
    }
    @AfterEach void resetClock() { Clock.reset(); }
    SignupService.SignupRequest request(String email, String password, String confirm, String code) {
        return new SignupService.SignupRequest("Adam","Botros","adam",email,password,confirm,code);
    }
    SignupService.SignupRequest valid() { return request("adam@usc.edu","SecurePass123","SecurePass123","123456"); }
    void saved(Instant expiry, int attempts) throws Exception {
        when(codes.findUnused("adam@usc.edu")).thenReturn(Optional.of(
            new ResetCode(7,"adam@usc.edu",PasswordResetService.hash("123456"),attempts,expiry)));
    }
    void rejects(int status, org.junit.jupiter.api.function.Executable action) {
        assertEquals(status, assertThrows(ApiException.class, action).getStatus());
    }
    @Test void sendsSixDigitsAndStoresOnlyHash() throws Exception {
        service.requestCode(" ADAM@USC.EDU ");
        var hash = ArgumentCaptor.forClass(String.class);
        verify(codes).replaceSignupCode(eq("adam@usc.edu"),hash.capture(),eq(now.plusSeconds(600)));
        var message = ArgumentCaptor.forClass(String.class);
        verify(email).send(eq("adam@usc.edu"),anyString(),message.capture());
        var match = java.util.regex.Pattern.compile("code is ([0-9]{6})").matcher(message.getValue());
        assertTrue(match.find()); assertEquals(PasswordResetService.hash(match.group(1)),hash.getValue());
    }
    @Test void rejectsOtherDomains() {
        for (String value : new String[]{"adam@gmail.com","adam@usc.edu.fake.com","", "adam@ucla.edu"})
            rejects(400, () -> service.requestCode(value));
        rejects(400, () -> service.requestCode(null));
        verifyNoInteractions(codes,email);
    }
    @Test void registeredEmailCannotRequestCode() throws Exception {
        when(users.findByEmail("adam@usc.edu")).thenReturn(Optional.of(user));
        rejects(409, () -> service.requestCode("adam@usc.edu")); verifyNoInteractions(codes,email);
    }
    @Test void resendHasSixtySecondBoundary() throws Exception {
        saved(now.plusSeconds(600),0);
        rejects(429, () -> service.requestCode("adam@usc.edu"));
        Clock.advance(Duration.ofSeconds(60));
        service.requestCode("adam@usc.edu"); verify(email).send(anyString(),anyString(),anyString());
    }
    @Test void failedDeliveryIsReportedAndCodeRetired() throws Exception {
        when(codes.findUnused("adam@usc.edu")).thenReturn(Optional.empty(),Optional.of(
            new ResetCode(7,"adam@usc.edu","hash",0,now.plusSeconds(600))));
        doThrow(new jakarta.mail.MessagingException("provider failed")).when(email).send(anyString(),anyString(),anyString());
        rejects(503, () -> service.requestCode("adam@usc.edu")); verify(codes).markUsed(7,now);
    }
    @Test void validSignupHashesPasswordAndReturnsVerifiedUser() throws Exception {
        saved(now.plusSeconds(600),0);
        when(codes.createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any()))
            .thenReturn(user);
        assertEquals(user,service.signup(valid()));
        var passwordHash = ArgumentCaptor.forClass(String.class);
        verify(codes).createVerified(eq(7),eq("adam@usc.edu"),eq(PasswordResetService.hash("123456")),
            eq("adam"),passwordHash.capture(),eq("Adam"),eq("Botros"),eq(now));
        assertTrue(BCrypt.checkpw("SecurePass123",passwordHash.getValue()));
    }
    @Test void rejectsDuplicateUsername() throws Exception {
        when(users.findByUsername("adam")).thenReturn(Optional.of(user));
        rejects(409, () -> service.signup(valid())); verifyNoInteractions(codes);
    }
    @Test void rejectsDuplicateEmail() throws Exception {
        when(users.findByEmail("adam@usc.edu")).thenReturn(Optional.of(user));
        rejects(409, () -> service.signup(valid())); verifyNoInteractions(codes);
    }
    @Test void rejectsWeakOrMismatchedPasswords() {
        rejects(400, () -> service.signup(request("adam@usc.edu","short","short","123456")));
        rejects(400, () -> service.signup(request("adam@usc.edu","SecurePass123","different","123456")));
        rejects(400, () -> service.signup(request("adam@usc.edu","é".repeat(40),"é".repeat(40),"123456")));
        verifyNoInteractions(codes);
    }
    @Test void rejectsMissingNamesAndBadUsername() {
        rejects(400, () -> service.signup(new SignupService.SignupRequest(" ","Botros","adam","adam@usc.edu","SecurePass123","SecurePass123","123456")));
        rejects(400, () -> service.signup(new SignupService.SignupRequest("Adam","Botros","a!","adam@usc.edu","SecurePass123","SecurePass123","123456")));
    }
    @Test void rejectsMissingOrUsedCode() { rejects(400, () -> service.signup(valid())); }
    @Test void wrongCodeCountsAttempt() throws Exception {
        saved(now.plusSeconds(600),0);
        rejects(400, () -> service.signup(request("adam@usc.edu","SecurePass123","SecurePass123","654321")));
        verify(codes).useAttempt(7, PasswordResetService.MAX_ATTEMPTS);
        verify(codes,never()).createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void malformedCodeCountsAttempt() throws Exception {
        saved(now.plusSeconds(600),0);
        rejects(400, () -> service.signup(request("adam@usc.edu","SecurePass123","SecurePass123",null)));
        verify(codes).useAttempt(7, PasswordResetService.MAX_ATTEMPTS);
    }
    @Test void exactExpiryIsRejected() throws Exception {
        saved(now,0); rejects(400, () -> service.signup(valid()));
    }
    @Test void fiveWrongGuessesBlockCorrectCode() throws Exception {
        saved(now.plusSeconds(600),5); rejects(400, () -> service.signup(valid()));
    }
    @Test void noGuessesLeftRejectsEvenTheRightCode() throws Exception {
        saved(now.plusSeconds(600),4);
        when(codes.useAttempt(7, PasswordResetService.MAX_ATTEMPTS)).thenReturn(false);
        rejects(400, () -> service.signup(valid()));
        verify(codes,never()).createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void rightCodeUsesAGuessBeforeCreatingTheAccount() throws Exception {
        saved(now.plusSeconds(600),0);
        when(codes.createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any()))
            .thenReturn(user);
        assertEquals(9, service.signup(valid()).userId());
        var order = inOrder(codes);
        order.verify(codes).useAttempt(7, PasswordResetService.MAX_ATTEMPTS);
        order.verify(codes).createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void simultaneousConsumptionCannotCreateSecondAccount() throws Exception {
        saved(now.plusSeconds(600),0);
        when(codes.createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any()))
            .thenReturn(null);
        rejects(400, () -> service.signup(valid()));
    }
    @Test void duplicateInsertRaceGivesConflict() throws Exception {
        saved(now.plusSeconds(600),0);
        when(codes.createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any()))
            .thenThrow(new SQLException("duplicate","23505"));
        rejects(409, () -> service.signup(valid()));
    }
    @Test void databaseFailureIsNotReportedAsSuccess() throws Exception {
        saved(now.plusSeconds(600),0);
        when(codes.createVerified(anyInt(),anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any()))
            .thenThrow(new SQLException("unavailable","08001"));
        assertThrows(SQLException.class, () -> service.signup(valid()));
    }
}
