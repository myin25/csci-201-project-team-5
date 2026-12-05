package edu.usc.team5.servlet;

import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.ListingRemovalService;
import edu.usc.team5.service.ListingRemovalService.RemovalException;
import edu.usc.team5.service.ListingService;
import edu.usc.team5.service.ListingService.InvalidListingException;
import edu.usc.team5.service.ListingService.SearchFilters;
import edu.usc.team5.service.ListingService.SearchResult;
import edu.usc.team5.util.Clock;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Searching listings (anyone) and removing them (admins only). The services are mocks. */
class ListingServletTest {

    private static final Instant NOW = Instant.parse("2026-12-04T18:00:00Z");

    private ListingService listings;
    private ListingRemovalService removals;
    private ListingServlet servlet;
    private final StringWriter out = new StringWriter();

    @BeforeEach
    void setUp() {
        Clock.setFixed(NOW);
        listings = mock(ListingService.class);
        removals = mock(ListingRemovalService.class);
        servlet = new ListingServlet(listings, removals);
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
    private HttpServletRequest request(String method, String pathInfo, Integer userId, String role,
                                       Map<String, String> params) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn(method);
        when(req.getPathInfo()).thenReturn(pathInfo);
        when(req.getRequestURI()).thenReturn("/api/listings" + (pathInfo == null ? "" : pathInfo));
        for (Map.Entry<String, String> param : params.entrySet()) {
            when(req.getParameter(param.getKey())).thenReturn(param.getValue());
        }
        if (userId != null) {
            HttpSession session = mock(HttpSession.class);
            when(session.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenReturn(userId);
            when(session.getAttribute(BaseApiServlet.SESSION_ROLE)).thenReturn(role);
            when(req.getSession(false)).thenReturn(session);
        }
        return req;
    }

    // ---------------------------------------------------------------- remove

    @Test
    void guestCannotRemoveListings() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("DELETE", "/42", null, null, Map.of()), res);

        verify(res).setStatus(401);
        verify(removals, never()).removeListing(anyInt());
    }

    @Test
    void regularUserCannotRemoveListings() throws Exception {
        HttpServletResponse res = response();
        servlet.service(request("DELETE", "/42", 5, "USER", Map.of()), res);

        verify(res).setStatus(403);
        assertTrue(out.toString().contains("Only admins can remove listings"));
        verify(removals, never()).removeListing(anyInt());
    }

    @Test
    void adminRemovesListing() throws Exception {
        when(removals.removeListing(42)).thenReturn(AuctionOutcome.cancelled(42, 7));
        HttpServletResponse res = response();

        servlet.service(request("DELETE", "/42", 1, "ADMIN", Map.of()), res);

        verify(removals).removeListing(42);
        assertTrue(out.toString().contains("\"removed\":true"));
    }

    @Test
    void removingAnEndedListingGets409() throws Exception {
        when(removals.removeListing(42)).thenThrow(new RemovalException(409, "That listing has already ended"));
        HttpServletResponse res = response();

        servlet.service(request("DELETE", "/42", 1, "ADMIN", Map.of()), res);

        verify(res).setStatus(409);
        assertTrue(out.toString().contains("already ended"));
    }

    // ---------------------------------------------------------------- search

    @Test
    void searchPassesFiltersAndReturnsListingsWithTheirGame() throws Exception {
        Listing listing = new Listing(41, 7, 3, "123", "18", 1, new BigDecimal("50.00"),
            new BigDecimal("85.00"), 11, NOW.minusSeconds(60), NOW.plusSeconds(222), ListingStatus.ACTIVE);
        Game game = new Game(3, "UCLA", NOW.plusSeconds(86400), "Coliseum", null);
        when(listings.searchListings(any())).thenReturn(List.of(new SearchResult(listing, game)));
        HttpServletResponse res = response();

        servlet.service(request("GET", null, null, null,
            Map.of("q", "ucla", "gameId", "3", "minPrice", "50", "maxPrice", "100.50",
                "endsWithinMinutes", "60")), res);

        ArgumentCaptor<SearchFilters> filters = ArgumentCaptor.forClass(SearchFilters.class);
        verify(listings).searchListings(filters.capture());
        assertEquals("ucla", filters.getValue().keyword);
        assertEquals(3, filters.getValue().gameId);
        assertEquals(new BigDecimal("100.50"), filters.getValue().maxPrice);
        assertEquals(60, filters.getValue().endsWithinMinutes);
        String json = out.toString();
        assertTrue(json.contains("\"count\":1"));
        assertTrue(json.contains("\"opponent\":\"UCLA\""));
        assertTrue(json.contains("\"currentPrice\":\"85.00\""));
    }

    @Test
    void badSearchGets400WithTheReason() throws Exception {
        when(listings.searchListings(any()))
            .thenThrow(new InvalidListingException("Minimum price can't be more than the maximum price"));
        HttpServletResponse res = response();

        servlet.service(request("GET", null, null, null, Map.of("minPrice", "100", "maxPrice", "50")), res);

        verify(res).setStatus(400);
        assertTrue(out.toString().contains("Minimum price"));
    }

    @Test
    void nonNumericPriceGets400() throws Exception {
        HttpServletResponse res = response();

        servlet.service(request("GET", null, null, null, Map.of("minPrice", "abc")), res);

        verify(res).setStatus(400);
        verify(listings, never()).searchListings(any());
    }
}
