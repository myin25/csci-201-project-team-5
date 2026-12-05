package edu.usc.team5.service;

import edu.usc.team5.model.Game;
import edu.usc.team5.util.Validator;
import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.util.Clock;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
 *
 * <p>Searching ({@link #searchListings}) is what the marketplace page uses: every open
 * auction, narrowed by a keyword, a game, a price range and how soon it ends.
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

    /** What the marketplace page filters by. Every field is optional (null = no filter). */
    public static class SearchFilters {
        public String keyword;
        public Integer gameId;
        public BigDecimal minPrice;
        public BigDecimal maxPrice;
        public Integer endsWithinMinutes;
    }

    /** One search result: the listing and the game it is for. */
    public record SearchResult(Listing listing, Game game) {}

    /** A rule the input broke. The message is shown to the user. */
    public static class InvalidListingException extends Exception {
        public InvalidListingException(String message) {
            super(message);
        }
    }

    private final DatabaseManager db;
    private final NotificationService notifications;

    public ListingService() {
        this(new DatabaseManager(), NotificationService.getInstance());
    }

    /** For tests: pass a mock DatabaseManager and a mock NotificationService. */
    public ListingService(DatabaseManager db, NotificationService notifications) {
        this.db = db;
        this.notifications = notifications;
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
        int listingId = db.createListing(listing);

        // Tell the seller their auction is live (AUCTION_STARTED). trySend never throws,
        // so a notification problem can't undo a listing that was already saved.
        notifications.trySend(sellerId, NotificationType.AUCTION_STARTED, listingId,
            "Your auction for USC vs " + game.opponent() + " (Section " + section
            + ", Row " + seatRow + ") is live.");

        return listingId;
    }

    // ---------------------------------------------------------------- search

    /**
     * Open auctions matching the filters, ending soonest first.
     *
     * <p>The keyword uses {@link DatabaseManager#searchListings} (opponent, location or
     * section). The other filters are applied here, on the open listings that came back.
     *
     * @throws InvalidListingException if a filter makes no sense (negative price, minimum
     *         above maximum, time window of zero)
     */
    public List<SearchResult> searchListings(SearchFilters filters)
            throws InvalidListingException, SQLException {
        if (filters == null) {
            filters = new SearchFilters();
        }
        if (filters.minPrice != null && filters.minPrice.signum() < 0) {
            throw new InvalidListingException("Minimum price can't be negative");
        }
        if (filters.maxPrice != null && filters.maxPrice.signum() < 0) {
            throw new InvalidListingException("Maximum price can't be negative");
        }
        if (filters.minPrice != null && filters.maxPrice != null
                && filters.minPrice.compareTo(filters.maxPrice) > 0) {
            throw new InvalidListingException(
                "Minimum price can't be more than the maximum price");
        }
        if (filters.endsWithinMinutes != null && filters.endsWithinMinutes <= 0) {
            throw new InvalidListingException("Time remaining must be more than 0 minutes");
        }

        String keyword = trimOrNull(filters.keyword);
        List<Listing> candidates;
        if (keyword != null) {
            candidates = db.searchListings(keyword);
        } else {
            candidates = db.getActiveListings();
        }

        Instant now = Clock.now();
        Instant endsBy = null;
        if (filters.endsWithinMinutes != null) {
            endsBy = now.plus(Duration.ofMinutes(filters.endsWithinMinutes));
        }

        Map<Integer, Optional<Game>> games = new HashMap<>();
        List<SearchResult> results = new ArrayList<>();
        for (Listing listing : candidates) {
            if (!listing.isActive()) {
                continue;
            }
            if (filters.gameId != null && listing.getGameId() != filters.gameId) {
                continue;
            }
            BigDecimal price = listing.getCurrentPrice();
            if (filters.minPrice != null && price.compareTo(filters.minPrice) < 0) {
                continue;
            }
            if (filters.maxPrice != null && price.compareTo(filters.maxPrice) > 0) {
                continue;
            }
            if (endsBy != null && listing.getEndTime().isAfter(endsBy)) {
                continue;
            }
            Optional<Game> game = games.get(listing.getGameId());
            if (game == null) {
                game = db.getGameById(listing.getGameId());
                games.put(listing.getGameId(), game);
            }
            if (game.isPresent()) {
                results.add(new SearchResult(listing, game.get()));
            }
        }
        results.sort(Comparator.comparing(result -> result.listing().getEndTime()));
        return results;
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
