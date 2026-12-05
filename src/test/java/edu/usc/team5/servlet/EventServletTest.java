package edu.usc.team5.servlet;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.EventService;
import edu.usc.team5.util.Clock;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Who may add games, and the JSON the calendar page reads. DatabaseManager is a mock. */
class EventServletTest {

    private static final Instant NOW = Instant.parse("2026-11-30T18:00:00Z");
    private static final Instant GAME_DAY = Instant.parse("2026-12-06T03:30:00Z");

    private DatabaseManager db;
    private EventServlet servlet;
    private final StringWriter out = new StringWriter();

    @BeforeEach
    void setUp() throws Exception {
        Clock.setFixed(NOW);
        db = mock(DatabaseManager.class);
        when(db.getGamesByRange(any(), any())).thenReturn(List.of());
        servlet = new EventServlet(new EventService(db));
    }

    @AfterEach
    void resetClock() {
        Clock.reset();
    }

    private HttpServletResponse response() throws Exception {
        HttpServletResponse res = mock(HttpServletResponse.class);
        when(res.getWriter()).thenReturn(new PrintWriter(out, true));
        return res;
    }

    /** userId null = guest. */
    private HttpServletRequest request(String method, String pathInfo, String body, Integer userId, String role)
            throws Exception {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn(method);
        when(req.getPathInfo()).thenReturn(pathInfo);
        when(req.getRequestURI()).thenReturn("/api/events" + (pathInfo == null ? "" : pathInfo));
        when(req.getContentType()).thenReturn("application/json");
        when(req.getReader()).thenReturn(new BufferedReader(new StringReader(body)));
        if (userId != null) {
            HttpSession session = mock(HttpSession.class);
            when(session.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenReturn(userId);
            when(session.getAttribute(BaseApiServlet.SESSION_ROLE)).thenReturn(role);
            when(req.getSession(false)).thenReturn(session);
        }
        return req;
    }

    private static final String NEW_GAME =
        "{\"opponent\":\"UCLA\",\"gameDate\":\"2026-12-06T03:30:00Z\",\"location\":\"LA Memorial Coliseum\"}";

    // ---------------------------------------------------------------- POST: who may add games

    @Test
    void guestCannotAddGames() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("POST", null, NEW_GAME, null, null), res);
        verify(res).setStatus(401);
        verify(db, never()).createGame(anyString(), any(), anyString(), any());
    }

    @Test
    void regularUserCannotAddGames() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("POST", null, NEW_GAME, 7, "USER"), res);
        verify(res).setStatus(403);
        assertEquals("{\"error\":\"Only admins can add games\"}", out.toString());
        verify(db, never()).createGame(anyString(), any(), anyString(), any());
    }

    @Test
    void adminAddsGame() throws Exception {
        when(db.createGame("UCLA", GAME_DAY, "LA Memorial Coliseum", null)).thenReturn(12);
        when(db.getGameById(12)).thenReturn(Optional.of(new Game(12, "UCLA", GAME_DAY, "LA Memorial Coliseum", null)));
        when(db.getListingsByGame(12)).thenReturn(List.of());

        HttpServletResponse res = response();
        servlet.service(request("POST", null, NEW_GAME, 1, "ADMIN"), res);

        verify(res).setStatus(201);
        assertTrue(out.toString().contains("\"gameId\":12"), out.toString());
        assertTrue(out.toString().contains("\"opponent\":\"UCLA\""), out.toString());
    }

    @Test
    void invalidGameGets400WithTheReason() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("POST", null,
            "{\"opponent\":\"\",\"gameDate\":\"2026-12-06T03:30:00Z\",\"location\":\"Coliseum\"}", 1, "ADMIN"), res);
        verify(res).setStatus(400);
        assertEquals("{\"error\":\"Opponent is required\"}", out.toString());
    }

    @Test
    void badDateFormatGets400() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("POST", null,
            "{\"opponent\":\"UCLA\",\"gameDate\":\"next friday\",\"location\":\"Coliseum\"}", 1, "ADMIN"), res);
        verify(res).setStatus(400);
    }

    // ---------------------------------------------------------------- GET

    @Test
    void calendarMonthListsGamesWithCounts() throws Exception {
        Game game = new Game(3, "UCLA", GAME_DAY, "Coliseum", null);
        when(db.getGamesByRange(Instant.parse("2026-12-01T08:00:00Z"), Instant.parse("2027-01-01T08:00:00Z")))
            .thenReturn(List.of(game));
        BigDecimal price = new BigDecimal("55.50");
        when(db.getListingsByGame(3)).thenReturn(List.of(new Listing(1, 7, 3, "25", "10", 2, price, price,
            null, NOW, NOW.plusSeconds(3600), ListingStatus.ACTIVE)));

        HttpServletRequest req = request("GET", null, "", null, null);
        when(req.getParameter("month")).thenReturn("2026-12");
        HttpServletResponse res = response();
        servlet.service(req, res);

        String json = out.toString();
        assertTrue(json.contains("\"month\":\"2026-12\""), json);
        assertTrue(json.contains("\"canCreate\":false"), json);
        assertTrue(json.contains("\"activeListingCount\":1"), json);
        assertTrue(json.contains("\"lowestPrice\":\"55.50\""), json);   // money stays a string
        assertTrue(!json.contains("\"listings\""), "month view leaves listing details out: " + json);
    }

    @Test
    void adminSeesCanCreate() throws Exception {
        HttpServletRequest req = request("GET", null, "", 1, "ADMIN");
        when(req.getParameter("month")).thenReturn("2026-12");
        servlet.service(req, response());
        assertTrue(out.toString().contains("\"canCreate\":true"), out.toString());
    }

    @Test
    void badMonthGets400() throws Exception {
        HttpServletRequest req = request("GET", null, "", null, null);
        when(req.getParameter("month")).thenReturn("December");
        HttpServletResponse res = response();
        servlet.service(req, res);
        verify(res).setStatus(400);
    }

    @Test
    void oneEventIncludesItsOpenListings() throws Exception {
        when(db.getGameById(3)).thenReturn(Optional.of(new Game(3, "UCLA", GAME_DAY, "Coliseum", "Rivalry")));
        BigDecimal price = new BigDecimal("40.00");
        when(db.getListingsByGame(3)).thenReturn(List.of(
            new Listing(8, 7, 3, "25", "10", 2, price, price, null, NOW, NOW.plusSeconds(600), ListingStatus.ACTIVE),
            new Listing(9, 7, 3, "30", "2", 1, price, price, null, NOW, NOW.plusSeconds(600), ListingStatus.CANCELLED)));

        HttpServletResponse res = response();
        servlet.service(request("GET", "/3", "", null, null), res);

        String json = out.toString();
        assertTrue(json.contains("\"listingId\":8"), json);
        assertTrue(!json.contains("\"listingId\":9"), "cancelled listing should be hidden: " + json);
        assertTrue(json.contains("\"currentPrice\":\"40.00\""), json);
    }

    @Test
    void missingEventGets404() throws Exception {
        when(db.getGameById(99)).thenReturn(Optional.empty());
        HttpServletResponse res = response();
        servlet.service(request("GET", "/99", "", null, null), res);
        verify(res).setStatus(404);
    }
}
