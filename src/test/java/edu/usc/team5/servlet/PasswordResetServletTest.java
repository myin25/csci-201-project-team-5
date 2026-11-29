package edu.usc.team5.servlet;

import edu.usc.team5.service.PasswordResetService;
import edu.usc.team5.testing.ServletCall;
import edu.usc.team5.testing.Fakes.FakeEmailService;
import edu.usc.team5.testing.Fakes.FakePasswordResetDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordResetServletTest {

    private FakeUserDAO users;
    private FakeEmailService email;
    private PasswordResetServlet servlet;
    private int tommy;

    @BeforeEach
    void setUp() {
        users = new FakeUserDAO();
        email = new FakeEmailService();
        servlet = new PasswordResetServlet(new PasswordResetService(users, new FakePasswordResetDAO(), email));
        tommy = users.add("tommy", "OldPassword1", "0.00");
    }

    private static String confirmBody(String code) {
        return "{\"email\":\"tommy@usc.edu\",\"code\":\"" + code
            + "\",\"newPassword\":\"NewPassword2\",\"confirmPassword\":\"NewPassword2\"}";
    }

    @Test
    void aLoggedOutUserCanResetTheirPassword() throws Exception {
        assertEquals(200, ServletCall.post(servlet, "/request", "{\"email\":\"tommy@usc.edu\"}", null).status());
        assertEquals(200, ServletCall.post(servlet, "/confirm", confirmBody(email.lastCode()), null).status());
        assertTrue(BCrypt.checkpw("NewPassword2", users.get(tommy).passwordHash()));
    }

    @Test
    void requestAnswersTheSameForKnownAndUnknownEmails() throws Exception {
        ServletCall known = ServletCall.post(servlet, "/request", "{\"email\":\"tommy@usc.edu\"}", null);
        ServletCall unknown = ServletCall.post(servlet, "/request", "{\"email\":\"nobody@usc.edu\"}", null);
        ServletCall missing = ServletCall.post(servlet, "/request", "{}", null);
        assertEquals(200, known.status());
        assertEquals(200, unknown.status());
        assertEquals(known.text(), unknown.text());
        assertEquals(known.text(), missing.text());
        assertEquals(1, email.recipients.size());
    }

    @Test
    void wrongCodeIs400AndLeavesThePasswordAlone() throws Exception {
        ServletCall.post(servlet, "/request", "{\"email\":\"tommy@usc.edu\"}", null);
        ServletCall reply = ServletCall.post(servlet, "/confirm", confirmBody("abcdef"), null);
        assertEquals(400, reply.status());
        assertEquals("That code is invalid or has expired. Request a new one.", reply.error());
        assertTrue(BCrypt.checkpw("OldPassword1", users.get(tommy).passwordHash()));
    }

    @Test
    void badRequestsAre400Or404NotServerErrors() throws Exception {
        assertEquals(400, ServletCall.post(servlet, "/confirm", "{}", null).status());
        assertEquals(400, ServletCall.post(servlet, "/confirm", "not json", null).status());
        assertEquals(400, ServletCall.post(servlet, "/request", "", null).status());
        assertEquals(404, ServletCall.post(servlet, "/other", "{}", null).status());
    }
}
