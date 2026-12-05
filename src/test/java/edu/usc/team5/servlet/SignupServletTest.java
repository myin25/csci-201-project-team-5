package edu.usc.team5.servlet;

import edu.usc.team5.service.SignupService;
import edu.usc.team5.model.User;
import jakarta.servlet.http.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.math.BigDecimal;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SignupServletTest {
    SignupService signup = mock(SignupService.class);
    HttpServletRequest req = mock(HttpServletRequest.class);
    HttpServletResponse res = mock(HttpServletResponse.class);
    HttpSession session = mock(HttpSession.class);
    StringWriter output = new StringWriter();
    void send(String path, String body) throws Exception {
        when(req.getMethod()).thenReturn("POST");
        when(req.getPathInfo()).thenReturn(path);
        when(req.getContentType()).thenReturn("application/json");
        when(req.getReader()).thenReturn(new BufferedReader(new StringReader(body)));
        when(req.getSession(true)).thenReturn(session);
        when(res.getWriter()).thenReturn(new PrintWriter(output));
        new SignupServlet(signup).service(req,res);
    }
    @Test void requestCodeDoesNotLogInOrExposeCode() throws Exception {
        send("/request-code","{\"email\":\"adam@usc.edu\"}");
        verify(signup).requestCode("adam@usc.edu"); verify(res).setStatus(200);
        verify(req,never()).changeSessionId();
        assertFalse(output.toString().contains("tokenHash"));
    }
    @Test void signupRotatesSessionAndReturnsSafeUser() throws Exception {
        when(signup.signup(any())).thenReturn(new User(9,"adam","adam@usc.edu","secretHash","Adam","Botros",null,true,
            User.Role.USER,BigDecimal.ZERO,Instant.EPOCH,Instant.EPOCH));
        send(null,"{}");
        verify(res).setStatus(201);
        var order = inOrder(req,session);
        order.verify(req).changeSessionId();
        order.verify(session).setAttribute("userId",9);
        verify(session).setAttribute("role","USER");
        assertFalse(output.toString().contains("secretHash"));
        assertTrue(output.toString().contains("\"verified\":true"));
    }
    @Test void validationFailureDoesNotCreateSession() throws Exception {
        when(signup.signup(any())).thenThrow(new ApiException(400,"Invalid code"));
        send(null,"{}"); verify(res).setStatus(400); verify(req,never()).getSession(true);
    }
    @Test void rejectsUnknownRoute() throws Exception {
        send("/unknown","{}"); verify(res).setStatus(404); verifyNoInteractions(signup);
    }
    @Test void rejectsMalformedJson() throws Exception {
        send(null,"{broken"); verify(res).setStatus(400); verifyNoInteractions(signup);
    }
}
