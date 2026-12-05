package edu.usc.team5.servlet;

import edu.usc.team5.service.ListingService;
import edu.usc.team5.service.ListingService.NewListing;
import edu.usc.team5.service.ListingService.InvalidListingException;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

/**
 * Creating ticket listings for games on the USC calendar.
 *
 * <ul>
 *   <li>{@code POST /api/listings} - create a ticket auction for an existing game.
 *       Body:
 *       {@code {"gameId":1,"section":"25","seatRow":"10","quantity":1,"startingPrice":"50.00","endTime":"2026-12-05T03:00:00Z"}}</li>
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
@WebServlet("/api/listings")
public class ListingServlet extends BaseApiServlet {

    private final ListingService listingService =
        new ListingService();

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
}
