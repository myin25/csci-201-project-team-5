package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.util.Clock;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;

public class ListingService {

    public static class NewListing {
        public int gameId;
        public String section;
        public String seatRow;
        public int quantity;
        public BigDecimal startingPrice;
        public Instant endTime;
    }

    public static class InvalidListingException extends Exception {
        public InvalidListingException(String message) {
            super(message);
        }
    }

    private final DatabaseManager db;

    public ListingService() {
        this(new DatabaseManager());
    }

    public ListingService(DatabaseManager db) {
        this.db = db;
    }

    public int createListing(int sellerId, NewListing input)
            throws InvalidListingException, SQLException {

        if (input == null) {
            throw new InvalidListingException(
                "Please fill in the listing details");
        }

        String section = trimOrNull(input.section);
        String seatRow = trimOrNull(input.seatRow);

        if (section == null || section.length() > 10) {
            throw new InvalidListingException(
                "Section must contain 1 to 10 characters");
        }

        if (seatRow == null || seatRow.length() > 10) {
            throw new InvalidListingException(
                "Seat row must contain 1 to 10 characters");
        }

        if (input.quantity < 1 || input.quantity > 10) {
            throw new InvalidListingException(
                "Quantity must be between 1 and 10");
        }

        if (input.startingPrice == null
                || input.startingPrice.signum() <= 0) {
            throw new InvalidListingException(
                "Starting price must be greater than zero");
        }

        if (input.startingPrice.scale() > 2
                || input.startingPrice.compareTo(
                    new BigDecimal("99999999.99")) > 0) {
            throw new InvalidListingException(
                "Invalid starting price");
        }

        if (db.getGameById(input.gameId).isEmpty()) {
            throw new InvalidListingException(
                "Game does not exist");
        }

        Instant now = Clock.now();

        if (input.endTime == null
                || !input.endTime.isAfter(now.truncatedTo(
                    java.time.temporal.ChronoUnit.SECONDS).plusSeconds(1))) {
            throw new InvalidListingException(
                "Auction end time must be in the future");
        }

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

        return db.createListing(listing);
    }

    private static String trimOrNull(String value) {
        if (value == null) {
            return null;
        }

        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}