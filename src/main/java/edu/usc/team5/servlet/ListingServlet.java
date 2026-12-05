package edu.usc.team5.servlet;

import edu.usc.team5.model.AuctionOutcome;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.realtime.AuctionEvent;
import edu.usc.team5.realtime.AuctionRooms;
import edu.usc.team5.service.ListingRemovalService;
import edu.usc.team5.service.ListingRemovalService.RemovalException;
import edu.usc.team5.service.ListingService;
import edu.usc.team5.service.ListingService.NewListing;
import edu.usc.team5.service.ListingService.InvalidListingException;
import edu.usc.team5.service.ListingService.SearchFilters;
import edu.usc.team5.service.ListingService.SearchResult;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ticket listings: creating them, searching them, and admins removing them.
 *
 * <ul>
 *   <li>{@code POST /api/listings} - create a ticket auction for an existing game.
 *       Body:
 *       {@code {"gameId":1,"section":"25","seatRow":"10","quantity":1,"startingPrice":"50.00","endTime":"2026-12-05T03:00:00Z"}}</li>
 *   <li>{@code GET /api/listings?q=&gameId=&minPrice=&maxPrice=&endsWithinMinutes=} - open
 *       auctions for the marketplace page, ending soonest first. Every parameter is optional,
 *       and no login is needed, so guests can browse.</li>
 *   <li>{@code DELETE /api/listings/{id}} - an admin removes a running listing. 401 for
 *       guests, 403 for anyone who is not an admin.</li>
 * </ul>
 *
 * <p>Creating a listing requires a logged-in user. The seller's ID comes from
 * the session rather than the request body, so a user cannot create a listing
 * on behalf of another user by supplying a different seller ID.
 *
 * <p>Validation and database insertion are handled by {@link ListingService}.
 * A successful request returns HTTP 201 with the newly created listing ID.
 * Invalid listing details return HTTP 400 with a message explaining what
 * needs to be corrected.
 */
@WebServlet({"/api/listings", "/api/listings/*"})
public class ListingServlet extends BaseApiServlet {

    private final transient ListingService listingService;
    private final transient ListingRemovalService removalService;

    public ListingServlet() {
        this(new ListingService(), new ListingRemovalService());
    }

    /** For tests: pass mocks. */
    ListingServlet(ListingService listingService, ListingRemovalService removalService) {
        this.listingService = listingService;
        this.removalService = removalService;
    }

    @Override
    protected void doPost(HttpServletRequest req,
                          HttpServletResponse res)
            throws ServletException, IOException {

        // The seller is the authenticated user, not a value supplied by the form.
        int sellerId = requireUserId(req);
        NewListing input = readJson(req, NewListing.class);

        try {
            int listingId = listingService.createListing(
                sellerId, input);

            writeJson(res, HttpServletResponse.SC_CREATED,
                Map.of("listingId", listingId));

        } catch (InvalidListingException e) {
            throw new ApiException(
                HttpServletResponse.SC_BAD_REQUEST,
                e.getMessage());

        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    // ---------------------------------------------------------------- search

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        SearchFilters filters = new SearchFilters();
        filters.keyword = req.getParameter("q");
        filters.gameId = intParam(req, "gameId");
        filters.minPrice = moneyParam(req, "minPrice");
        filters.maxPrice = moneyParam(req, "maxPrice");
        filters.endsWithinMinutes = intParam(req, "endsWithinMinutes");

        try {
            List<SearchResult> results = listingService.searchListings(filters);
            List<Map<String, Object>> listings = new ArrayList<>();
            for (SearchResult result : results) {
                listings.add(resultBody(result));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("count", listings.size());
            body.put("listings", listings);
            writeJson(res, body);
        } catch (InvalidListingException e) {
            throw new ApiException(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    private static Map<String, Object> resultBody(SearchResult result) {
        Listing listing = result.listing();
        Game game = result.game();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("listingId", listing.getListingId());
        body.put("gameId", game.gameId());
        body.put("opponent", game.opponent());
        body.put("gameDate", game.gameDate().toString());
        body.put("location", game.location());
        body.put("section", listing.getSection());
        body.put("row", listing.getSeatRow());
        body.put("quantity", listing.getQuantity());
        // Money as a string, so it is never rounded by floating point
        body.put("currentPrice", listing.getCurrentPrice().toPlainString());
        body.put("hasBids", listing.hasBids());
        body.put("endTime", listing.getEndTime().toString());
        body.put("secondsLeft", listing.getSecondsLeft());
        return body;
    }

    /** A whole-number query parameter, or null when it is missing or blank. */
    private static Integer intParam(HttpServletRequest req, String name) {
        String value = req.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpServletResponse.SC_BAD_REQUEST, name + " must be a whole number");
        }
    }

    /** A dollar amount query parameter ("85" or "85.50"), or null when it is missing or blank. */
    private static BigDecimal moneyParam(HttpServletRequest req, String name) {
        String value = req.getParameter(name);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpServletResponse.SC_BAD_REQUEST, name + " must be a dollar amount");
        }
    }

    // ---------------------------------------------------------------- admin remove

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse res)
            throws ServletException, IOException {
        requireUserId(req);
        if (!"ADMIN".equals(currentRole(req))) {
            throw new ApiException(HttpServletResponse.SC_FORBIDDEN, "Only admins can remove listings");
        }
        int listingId = pathId(req, 0);

        try {
            AuctionOutcome outcome = removalService.removeListing(listingId);

            // The removal has committed. Tell everyone on the auction page and close the room,
            // which boots them off the live auction the same way a finished auction does.
            AuctionRooms.get().closeRoom(listingId,
                AuctionEvent.auctionEnded(outcome, "An admin removed this listing."));

            writeJson(res, Map.of("removed", true, "listingId", listingId));
        } catch (RemovalException e) {
            throw new ApiException(e.getStatus(), e.getMessage());
        } catch (SQLException e) {
            throw dbError(e);
        }
    }
}
