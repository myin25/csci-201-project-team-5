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

@WebServlet("/api/listings")
public class ListingServlet extends BaseApiServlet {

    private final ListingService listingService =
        new ListingService();

    @Override
    protected void doPost(HttpServletRequest req,
                          HttpServletResponse res)
            throws ServletException, IOException {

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