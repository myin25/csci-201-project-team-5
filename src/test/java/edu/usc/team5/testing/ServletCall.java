package edu.usc.team5.testing;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.mockito.ArgumentCaptor;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sends one request to a servlet and captures the answer, so servlet tests can check status
 * codes and JSON without running Tomcat. The request, response and session are Mockito mocks,
 * set up the same way as in BaseApiServletTest.
 *
 * <pre>
 * ServletCall call = ServletCall.post(servlet, "/funds", "{\"action\":\"add\",\"amount\":\"5\"}", userId);
 * assertEquals(200, call.status());
 * </pre>
 */
public final class ServletCall {

    private final HttpServletResponse response;
    private final StringWriter body;

    private ServletCall(HttpServletResponse response, StringWriter body) {
        this.response = response;
        this.body = body;
    }

    /** @param userId the logged-in user, or null for a guest */
    public static ServletCall get(HttpServlet servlet, String pathInfo, Integer userId) throws Exception {
        return send(servlet, "GET", pathInfo, "", userId, null);
    }

    /** A GET to /api/notifications?all=true. */
    public static ServletCall getAll(HttpServlet servlet, Integer userId) throws Exception {
        return send(servlet, "GET", null, "", userId, "true");
    }

    /** @param userId the logged-in user, or null for a guest */
    public static ServletCall post(HttpServlet servlet, String pathInfo, String json, Integer userId)
            throws Exception {
        return send(servlet, "POST", pathInfo, json, userId, null);
    }

    private static ServletCall send(HttpServlet servlet, String method, String pathInfo, String json,
                                    Integer userId, String allParam) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getPathInfo()).thenReturn(pathInfo);
        when(request.getRequestURI()).thenReturn("/api/test" + (pathInfo == null ? "" : pathInfo));
        when(request.getContentType()).thenReturn("application/json");
        when(request.getReader()).thenReturn(new BufferedReader(new StringReader(json)));
        when(request.getParameter("all")).thenReturn(allParam);
        when(request.getDateHeader("If-Modified-Since")).thenReturn(-1L);
        if (userId != null) {
            HttpSession session = mock(HttpSession.class);
            when(session.getAttribute("userId")).thenReturn(userId);
            when(request.getSession(false)).thenReturn(session);
        }

        StringWriter body = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(body, true));

        servlet.service(request, response);
        return new ServletCall(response, body);
    }

    /** The HTTP status the servlet set. */
    public int status() {
        ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
        verify(response).setStatus(status.capture());
        return status.getValue();
    }

    public String text() {
        return body.toString();
    }

    public JsonObject json() {
        return JsonParser.parseString(body.toString()).getAsJsonObject();
    }

    /** The "error" message of an error answer. */
    public String error() {
        return json().get("error").getAsString();
    }
}
