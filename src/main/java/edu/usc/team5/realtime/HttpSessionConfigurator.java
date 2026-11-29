package edu.usc.team5.realtime;

import jakarta.servlet.http.HttpSession;
import jakarta.websocket.HandshakeResponse;
import jakarta.websocket.server.HandshakeRequest;
import jakarta.websocket.server.ServerEndpointConfig;

/**
 * Hands the browser's logged-in HTTP session to the WebSocket endpoint.
 *
 * A WebSocket has no {@code HttpServletRequest}, so by default it has no idea who is connected
 * and the endpoint would have to trust a user id sent by the browser, which anyone could
 * change. The upgrade from HTTP to WebSocket does carry the session, but only during the
 * handshake, so it is copied into the endpoint's user properties here and read in
 * {@code onOpen}.
 *
 * <p>This is why a bid placed over the WebSocket is as trustworthy as one posted to the
 * servlet: both identify the bidder from the server-side session, never from the message.
 *
 * <p><b>Known limitation.</b> {@code config.getUserProperties()} belongs to the endpoint, not
 * to one connection; the container copies it into the new session's own properties right after
 * this method runs. That copy is what {@code onOpen} reads, so each connection gets its own
 * value, but two handshakes landing in the same instant could in principle overwrite each
 * other before either copy happens. The WebSocket API offers no per-connection map at
 * handshake time, so this is the pattern available. {@link AuctionSocket} takes the
 * user id from the session object itself, never from anything the browser sends. Worth a second
 * look if we ever see a bid attributed to the wrong user under load; the fix would be an
 * upgrade-time servlet filter that stamps the id into the request.
 */
public class HttpSessionConfigurator extends ServerEndpointConfig.Configurator {

    /** Key for the HttpSession in {@code ServerEndpointConfig.getUserProperties()}. */
    public static final String HTTP_SESSION = "httpSession";

    @Override
    public void modifyHandshake(ServerEndpointConfig config, HandshakeRequest request,
                                HandshakeResponse response) {
        Object session = request.getHttpSession();
        if (session instanceof HttpSession httpSession) {
            config.getUserProperties().put(HTTP_SESSION, httpSession);
        } else {
            // A guest, or a session that expired between loading the page and connecting.
            // Watching is still allowed; bidding is refused in onMessage.
            config.getUserProperties().remove(HTTP_SESSION);
        }
    }
}
