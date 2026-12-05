package edu.usc.team5.servlet;

import com.google.gson.JsonParser;
import edu.usc.team5.dao.ListingDAO;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.util.Clock;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionServletTest {
    @Test
    void summaryReportsTheLatestBidWithoutLoadingSeatOrWatcherDetails() throws Exception {
        Instant now = Instant.parse("2026-12-04T18:00:00Z");
        Clock.setFixed(now);
        try {
            ListingDAO listings = mock(ListingDAO.class);
            when(listings.find(1)).thenReturn(Optional.of(new Listing(1, 2, 3, "4", "5", 1,
                new BigDecimal("50.00"), new BigDecimal("65.00"), 9,
                now.minusSeconds(180), now.plusSeconds(70), ListingStatus.ACTIVE)));
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getPathInfo()).thenReturn("/1");
            when(request.getParameter("view")).thenReturn("summary");
            HttpSession session = mock(HttpSession.class);
            when(session.getAttribute(BaseApiServlet.SESSION_USER_ID)).thenReturn(9);
            when(request.getSession(false)).thenReturn(session);
            HttpServletResponse response = mock(HttpServletResponse.class);
            StringWriter output = new StringWriter();
            when(response.getWriter()).thenReturn(new PrintWriter(output));

            new AuctionServlet(listings).doGet(request, response);

            verify(response).setHeader("Cache-Control", "no-store");
            var summary = JsonParser.parseString(output.toString()).getAsJsonObject();
            assertEquals("65.00", summary.get("currentPrice").getAsString());
            assertEquals(9, summary.get("highestBidderId").getAsInt());
            assertEquals(70, summary.get("secondsLeft").getAsInt());
            assertTrue(summary.get("active").getAsBoolean());
            assertTrue(summary.get("isHighestBidder").getAsBoolean());
            assertFalse(summary.has("admitted"));
            assertFalse(summary.has("watchers"));
        } finally {
            Clock.reset();
        }
    }
}
