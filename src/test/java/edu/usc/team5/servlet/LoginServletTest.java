package edu.usc.team5.servlet;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import edu.usc.team5.service.AuthService;
import edu.usc.team5.testing.Fakes.FakeLoginAttemptDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** LoginServlet and LogoutServlet, with the request, response and session mocked. */
class LoginServletTest {

    private static final String PASSWORD = "Trojans2026!";

    private FakeUserDAO users;
    private LoginServlet login;
    private int tommy;

    // Filled in by send()
    private HttpServletRequest request;
    private HttpServletResponse response;
    private HttpSession session;
    private StringWriter body;

    @BeforeEach
    void setUp() {
        users = new FakeUserDAO();
        login = new LoginServlet(new AuthService(users, new FakeLoginAttemptDAO()), users);
        tommy = users.add("tommy", PASSWORD, "1000.00");
    }

    /** @param loggedInAs the user id already in the session, or null for a guest with no session */
    private void send(HttpServlet servlet, String method, String json, Integer loggedInAs) throws Exception {
        request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getRequestURI()).thenReturn("/api/test");
        when(request.getRemoteAddr()).thenReturn("10.0.0.7");
        when(request.getContentType()).thenReturn("application/json");
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader(json)));
        session = mock(HttpSession.class);
        when(request.getSession(true)).thenReturn(session);
        when(request.getSession()).thenReturn(session);
        if (loggedInAs != null) {
            when(session.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenReturn(loggedInAs);
            when(request.getSession(false)).thenReturn(session);
        }
        body = new StringWriter();
        response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(body, true));
        servlet.service(request, response);
    }

    private int status() {
        ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
        verify(response).setStatus(status.capture());
        return status.getValue();
    }

    private JsonObject json() {
        return JsonParser.parseString(body.toString()).getAsJsonObject();
    }

    @Test
    void rightPasswordStartsASessionWithANewId() throws Exception {
        send(login, "POST", "{\"username\":\"tommy\",\"password\":\"" + PASSWORD + "\"}", null);

        assertEquals(200, status());
        assertEquals(tommy, json().get("userId").getAsInt());
        assertEquals("USER", json().get("role").getAsString());
        assertTrue(json().get("verified").getAsBoolean());
        assertFalse(json().has("passwordHash"));
        var order = inOrder(request, session);
        order.verify(request).changeSessionId();
        order.verify(session).setAttribute(BaseApiServlet.SESSION_USER_ID, tommy);
        verify(session).setAttribute(BaseApiServlet.SESSION_ROLE, "USER");
    }

    @Test
    void wrongPasswordIs401AndStartsNoSession() throws Exception {
        send(login, "POST", "{\"username\":\"tommy\",\"password\":\"nope\"}", null);

        assertEquals(401, status());
        assertEquals("Invalid username or password", json().get("error").getAsString());
        verify(session, never()).setAttribute(anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void missingBodyIs400() throws Exception {
        send(login, "POST", "", null);
        assertEquals(400, status());
    }

    @Test
    void guestAskingWhoIsLoggedInGetsLoggedInFalse() throws Exception {
        send(login, "GET", "", null);

        assertEquals(200, status());
        assertFalse(json().get("loggedIn").getAsBoolean());
    }

    @Test
    void loggedInUserGetsTheirDetailsButNotTheHash() throws Exception {
        send(login, "GET", "", tommy);

        assertTrue(json().get("loggedIn").getAsBoolean());
        assertEquals("tommy", json().get("username").getAsString());
        assertFalse(json().has("passwordHash"));
    }

    @Test
    void sessionForADeletedAccountIsEnded() throws Exception {
        send(login, "GET", "", 999);

        assertFalse(json().get("loggedIn").getAsBoolean());
        verify(session).invalidate();
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        send(new LogoutServlet(), "POST", "", tommy);

        assertEquals(200, status());
        verify(session).invalidate();
    }

    @Test
    void logoutWithNoSessionStillSucceeds() throws Exception {
        send(new LogoutServlet(), "POST", "", null);

        assertEquals(200, status());
        verify(session, never()).invalidate();
    }
}
