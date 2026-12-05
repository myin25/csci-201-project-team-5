package edu.usc.team5.realtime;

import edu.usc.team5.servlet.BaseApiServlet;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.Session;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuctionSocketTest {
    @Test
    void invalidatedHttpSessionRevokesTheOpenSocketIdentity() {
        Session socket = mock(Session.class);
        HttpSession http = mock(HttpSession.class);
        when(socket.getUserProperties()).thenReturn(Map.of(HttpSessionConfigurator.HTTP_SESSION, http));
        when(http.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenReturn(42);
        assertTrue(AuctionSocket.hasCurrentSession(socket, 42));

        when(http.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenThrow(IllegalStateException.class);
        assertFalse(AuctionSocket.hasCurrentSession(socket, 42));
    }
}
