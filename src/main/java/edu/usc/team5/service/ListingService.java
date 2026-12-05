package edu.usc.team5.service;

import edu.usc.team5.model.Game;
import edu.usc.team5.util.Validator;
import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.util.Clock;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;

/**
 * Listings: ticket auctions posted by users for existing USC games.
 *
 * <p>Creating a listing validates the submitted details and adds
 * the listing and its associated tickets to the database through
 * {@link DatabaseManager}.
 *
 * <p>Authentication is handled in
 * {@link edu.usc.team5.servlet.ListingServlet}, which retrieves
 * the seller's user ID from the session.
 *
 * <p>Listing details are checked using the shared {@link Validator}
 * rules. Auctions must last at least five minutes and end no later
 * than the game's kickoff.
 */
public class ListingService {

    /** What a user fills in to create a ticket listing. */
    public static class NewListing {
        public int gameId;
        public String section;
        public String seatRow;
        public int quantity;
        public BigDecimal startingPrice;
        public Instant endTime;
    }

    /** A rule the input broke. The message is shown to the user. */
    public static class InvalidListingException extends Exception {
        public InvalidListingException(String message) {
            super(message);
        }
    }

    private final DatabaseManager db;

    public ListingService() {
        this(new DatabaseManager());
    }

    /** For tests: pass a mock DatabaseManager. */
    public ListingService(DatabaseManager db) {
        this.db = db;
    }

    // ---------------------------------------------------------------- create

    /**
     * Validates and creates a ticket listing for an existing game.
     *
     * @param sellerId the authenticated user's ID
     * @param input the listing details submitted by the user
     * @return the new listing_id
     * @throws InvalidListingException if the listing details are
     *         invalid or the game does not exist
     * @throws SQLException if a database operation fails
     */
    public int createListing(int sellerId, NewListing input)
            throws InvalidListingException, SQLException {

        if (db.getUserById(sellerId).filter(User::verified).isEmpty()) {
            throw new ApiException(403, "Verify your USC email before selling");
        }

        if (input == null) {
            throw new InvalidListingException(
                "Please fill in the listing details");
        }

        // Normalize seat fields before validating their contents.
        String section = trimOrNull(input.section);
        String seatRow = trimOrNull(input.seatRow);

        if (!Validator.isValidSeatField(section)) {
            throw new InvalidListingException(
                "Section must contain 1 to 10 characters");
        }

        if (!Validator.isValidSeatField(seatRow)) {
            throw new InvalidListingException(
                "Seat row must contain 1 to 10 characters");
        }

        if (!Validator.isValidQuantity(input.quantity)) {
            throw new InvalidListingException(
                "Each listing must contain exactly one ticket");
        }

        if (input.startingPrice == null
                || input.startingPrice.signum() <= 0) {
            throw new InvalidListingException(
                "Starting price must be greater than zero");
        }

        if (!Validator.isValidPrice(input.startingPrice)) {
            throw new InvalidListingException(
                "Invalid starting price");
        }

        // Retrieve the game to verify that it exists and obtain its kickoff time.
        Game game = db.getGameById(input.gameId)
            .orElseThrow(() -> new InvalidListingException(
                "Game does not exist"));

        if (input.endTime == null
                || !input.endTime.isAfter(Clock.now())) {
            throw new InvalidListingException(
                "Auction end time must be in the future");
        }

        // Enforce the minimum auction duration and prevent auctions
        // from continuing after kickoff.
        if (!Validator.isValidEndTime(
                input.endTime, game.gameDate())) {
            throw new InvalidListingException(
                "Auction must last at least 5 minutes "
                + "and end no later than kickoff");
        }

        Instant now = Clock.now();

        // New listings are active immediately, with no highest bidder.
        // The current price starts at the seller's starting price.
        // The database assigns the listing ID when it is inserted.
        Listing listing = new Listing(
            0,
            sellerId,
            input.gameId,
            section,
            seatRow,
            input.quantity,
            input.startingPrice,
            input.startingPrice,
            null,
            now,
            input.endTime,
            ListingStatus.ACTIVE
        );

        // DatabaseManager inserts the listing and its associated tickets.
        return db.createListing(listing);
    }

    /** Removes surrounding whitespace and treats blank strings as null. */
    private static String trimOrNull(String value) {
        if (value == null) {
            return null;
        }

        String trimmed = value.trim();

        return trimmed.isEmpty() ? null : trimmed;
    }
}
