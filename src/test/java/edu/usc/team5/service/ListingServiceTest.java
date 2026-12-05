package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.model.NotificationType;
import edu.usc.team5.model.User;
import edu.usc.team5.servlet.ApiException;
import edu.usc.team5.service.ListingService.NewListing;
import edu.usc.team5.service.ListingService.InvalidListingException;
import edu.usc.team5.util.Clock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The rules for creating a ticket listing for an existing game.
 *
 * <p>DatabaseManager is a mock, so no database is needed.
 * Accepted listings are checked for their initial auction state,
 * and invalid listings must be refused before anything is inserted.
 *
 * <p>The clock is fixed so auction duration and kickoff validation
 * can be tested consistently regardless of when the tests are run.
 */
class ListingServiceTest {

    private static final Instant NOW =
        Instant.parse("2026-12-02T18:00:00Z");

    private static final int SELLER_ID = 7;
    private static final int GAME_ID = 3;

    private DatabaseManager db;
    private NotificationService notifications;
    private ListingService service;

    @BeforeEach
    void setUp() throws Exception {
        Clock.setFixed(NOW);
        db = mock(DatabaseManager.class);
        notifications = mock(NotificationService.class);
        service = new ListingService(db, notifications);
        when(db.getUserById(SELLER_ID)).thenReturn(Optional.of(new User(SELLER_ID, "seller",
            "seller@usc.edu", null, "Test", "Seller", null, true, User.Role.USER,
            BigDecimal.ZERO, null, NOW)));

        // An existing game with kickoff 24 hours from the fixed time.
        Game game = new Game(
            GAME_ID,
            "UCLA",
            NOW.plusSeconds(86400),
            "Coliseum",
            null
        );

        when(db.getGameById(GAME_ID))
            .thenReturn(Optional.of(game));
    }

    /** Restore the real clock so other tests are not affected. */
    @AfterEach
    void resetClock() {
        Clock.reset();
    }

    @Test
    void unverifiedSellerCannotCreateListing() throws Exception {
        when(db.getUserById(SELLER_ID)).thenReturn(Optional.of(new User(SELLER_ID, "seller",
            "seller@usc.edu", null, "Test", "Seller", null, false, User.Role.USER,
            BigDecimal.ZERO, null, NOW)));

        ApiException error = assertThrows(ApiException.class,
            () -> service.createListing(SELLER_ID, new NewListing()));
        assertEquals(403, error.getStatus());
        verify(db, never()).createListing(any());
    }

    /**
     * A valid listing that ends one hour from now.
     * Each test can change an individual field to check a specific rule
     * without having to rebuild the entire input.
     */
    private NewListing validListing() {
        NewListing input = new NewListing();

        input.gameId = GAME_ID;
        input.section = "101";
        input.seatRow = "A";
        input.quantity = 1;
        input.startingPrice = new BigDecimal("50.00");
        input.endTime = NOW.plusSeconds(3600);

        return input;
    }

    // ---------------------------------------------------------------- accepted

    @Test
    void validListingIsCreated() throws Exception {
        when(db.createListing(any(Listing.class)))
            .thenReturn(42);

        int id = service.createListing(
            SELLER_ID, validListing());

        assertEquals(42, id);

        // Capture the listing passed to DatabaseManager so its fields
        // can be checked without inserting anything into a real database.
        ArgumentCaptor<Listing> captor =
            ArgumentCaptor.forClass(Listing.class);

        verify(db).createListing(captor.capture());

        Listing saved = captor.getValue();

        assertEquals(SELLER_ID, saved.getSellerId());
        assertEquals(GAME_ID, saved.getGameId());
        assertEquals("101", saved.getSection());
        assertEquals("A", saved.getSeatRow());
        assertEquals(1, saved.getQuantity());

        assertEquals(new BigDecimal("50.00"),
            saved.getStartingPrice());

        // A new auction is active immediately, with its current price
        // equal to the starting price and no highest bidder.
        assertEquals(saved.getStartingPrice(),
            saved.getCurrentPrice());

        assertEquals(ListingStatus.ACTIVE,
            saved.getStatus());

        assertNull(saved.getHighestBidderId());

        assertEquals(NOW, saved.getStartTime());
        assertEquals(NOW.plusSeconds(3600),
            saved.getEndTime());
    }

    @Test
    void whitespaceIsTrimmed() throws Exception {
        NewListing input = validListing();

        input.section = "  101  ";
        input.seatRow = "  A  ";

        service.createListing(SELLER_ID, input);

        ArgumentCaptor<Listing> captor =
            ArgumentCaptor.forClass(Listing.class);

        verify(db).createListing(captor.capture());

        assertEquals("101", captor.getValue().getSection());
        assertEquals("A", captor.getValue().getSeatRow());
    }

    // ---------------------------------------------------------------- refused

    /**
     * Checks that invalid input produces the expected error message
     * and never reaches the database insertion method.
     */
    private void assertRefused(NewListing input, String message)
            throws Exception {

        InvalidListingException e = assertThrows(
            InvalidListingException.class,
            () -> service.createListing(SELLER_ID, input)
        );

        assertEquals(message, e.getMessage());

        verify(db, never()).createListing(any(Listing.class));
    }

    @Test
    void missingBodyIsRefused() throws Exception {
        assertRefused(null,
            "Please fill in the listing details");
    }

    @Test
    void blankSectionIsRefused() throws Exception {
        NewListing input = validListing();

        input.section = " ";

        assertRefused(input,
            "Section must contain 1 to 10 characters");
    }

    @Test
    void longSectionIsRefused() throws Exception {
        NewListing input = validListing();

        input.section = "x".repeat(11);

        assertRefused(input,
            "Section must contain 1 to 10 characters");
    }

    @Test
    void blankSeatRowIsRefused() throws Exception {
        NewListing input = validListing();

        input.seatRow = "";

        assertRefused(input,
            "Seat row must contain 1 to 10 characters");
    }

    @Test
    void zeroQuantityIsRefused() throws Exception {
        NewListing input = validListing();

        input.quantity = 0;

        assertRefused(input,
            "Each listing must contain exactly one ticket");
    }

    @Test
    void excessiveQuantityIsRefused() throws Exception {
        NewListing input = validListing();

        input.quantity = 2;

        assertRefused(input,
            "Each listing must contain exactly one ticket");
    }

    @Test
    void negativePriceIsRefused() throws Exception {
        NewListing input = validListing();

        input.startingPrice = new BigDecimal("-50.00");

        assertRefused(input,
            "Starting price must be greater than zero");
    }

    @Test
    void zeroPriceIsRefused() throws Exception {
        NewListing input = validListing();

        input.startingPrice = BigDecimal.ZERO;

        assertRefused(input,
            "Starting price must be greater than zero");
    }

    @Test
    void excessiveDecimalPlacesAreRefused() throws Exception {
        NewListing input = validListing();

        input.startingPrice = new BigDecimal("50.001");

        assertRefused(input, "Invalid starting price");
    }

    @Test
    void excessivePriceIsRefused() throws Exception {
        NewListing input = validListing();

        input.startingPrice = new BigDecimal("100000000.00");

        assertRefused(input, "Invalid starting price");
    }

    @Test
    void nonexistentGameIsRefused() throws Exception {
        NewListing input = validListing();

        input.gameId = 999;

        when(db.getGameById(999))
            .thenReturn(Optional.empty());

        assertRefused(input, "Game does not exist");
    }

    @Test
    void pastEndTimeIsRefused() throws Exception {
        NewListing input = validListing();

        input.endTime = NOW.minusSeconds(60);

        assertRefused(input,
            "Auction end time must be in the future");
    }

    @Test
    void missingEndTimeIsRefused() throws Exception {
        NewListing input = validListing();

        input.endTime = null;

        assertRefused(input,
            "Auction end time must be in the future");
    }

    @Test
    void priceAboveTeamMaximumIsRefused() throws Exception {
        NewListing input = validListing();

        // One cent above the shared Validator's $10,000 limit.
        input.startingPrice = new BigDecimal("10000.01");

        assertRefused(input, "Invalid starting price");
    }

    @Test
    void auctionShorterThanFiveMinutesIsRefused() throws Exception {
        NewListing input = validListing();

        // One second below the minimum auction duration.
        input.endTime = NOW.plusSeconds(299);

        assertRefused(input,
            "Auction must last at least 5 minutes "
            + "and end no later than kickoff");
    }

    @Test
    void auctionEndingAfterKickoffIsRefused() throws Exception {
        NewListing input = validListing();

        // One second after the game's scheduled kickoff.
        input.endTime = NOW.plusSeconds(86401);

        assertRefused(input,
            "Auction must last at least 5 minutes "
            + "and end no later than kickoff");
    }

    // ---------------------------------------------------------------- AUCTION_STARTED

    @Test
    void creatingAListingTellsTheSellerTheAuctionStarted() throws Exception {
        when(db.createListing(any(Listing.class))).thenReturn(42);

        service.createListing(SELLER_ID, validListing());

        verify(notifications).trySend(eq(SELLER_ID), eq(NotificationType.AUCTION_STARTED), eq(42),
            contains("USC vs UCLA"));
    }

    @Test
    void invalidListingSendsNoNotification() {
        NewListing input = validListing();
        input.quantity = 0;

        assertThrows(InvalidListingException.class, () -> service.createListing(SELLER_ID, input));

        verifyNoInteractions(notifications);
    }

    // ---------------------------------------------------------------- search

    /** An open listing for GAME_ID at the given price, ending the given minutes from NOW. */
    private static Listing openListing(int id, int gameId, String price, long minutesLeft) {
        return new Listing(id, SELLER_ID, gameId, "100", "5", 1,
            new BigDecimal(price), new BigDecimal(price), null,
            NOW.minusSeconds(60), NOW.plusSeconds(minutesLeft * 60), ListingStatus.ACTIVE);
    }

    private static List<Integer> ids(List<ListingService.SearchResult> results) {
        return results.stream().map(r -> r.listing().getListingId()).toList();
    }

    @Test
    void searchWithNoFiltersReturnsOpenListingsEndingSoonestFirst() throws Exception {
        when(db.getActiveListings()).thenReturn(List.of(
            openListing(1, GAME_ID, "50.00", 90),
            openListing(2, GAME_ID, "60.00", 10)));

        List<ListingService.SearchResult> results = service.searchListings(new ListingService.SearchFilters());

        assertEquals(List.of(2, 1), ids(results));
        assertEquals("UCLA", results.get(0).game().opponent());
    }

    @Test
    void searchKeywordUsesDatabaseSearch() throws Exception {
        when(db.searchListings("ucla")).thenReturn(List.of(openListing(3, GAME_ID, "50.00", 30)));
        ListingService.SearchFilters filters = new ListingService.SearchFilters();
        filters.keyword = "  ucla ";

        assertEquals(List.of(3), ids(service.searchListings(filters)));
        verify(db, never()).getActiveListings();
    }

    @Test
    void searchFiltersByPriceRangeInclusive() throws Exception {
        when(db.getActiveListings()).thenReturn(List.of(
            openListing(1, GAME_ID, "49.99", 30),
            openListing(2, GAME_ID, "50.00", 31),
            openListing(3, GAME_ID, "100.00", 32),
            openListing(4, GAME_ID, "100.01", 33)));
        ListingService.SearchFilters filters = new ListingService.SearchFilters();
        filters.minPrice = new BigDecimal("50");
        filters.maxPrice = new BigDecimal("100");

        assertEquals(List.of(2, 3), ids(service.searchListings(filters)));
    }

    @Test
    void searchFiltersByGameAndTimeLeft() throws Exception {
        when(db.getGameById(9)).thenReturn(Optional.of(
            new Game(9, "Oregon", NOW.plusSeconds(172800), "Coliseum", null)));
        when(db.getActiveListings()).thenReturn(List.of(
            openListing(1, GAME_ID, "50.00", 30),
            openListing(2, GAME_ID, "50.00", 120),
            openListing(3, 9, "50.00", 30)));
        ListingService.SearchFilters filters = new ListingService.SearchFilters();
        filters.gameId = GAME_ID;
        filters.endsWithinMinutes = 60;

        assertEquals(List.of(1), ids(service.searchListings(filters)));
    }

    @Test
    void searchSkipsListingsWhoseTimeRanOut() throws Exception {
        when(db.getActiveListings()).thenReturn(List.of(openListing(1, GAME_ID, "50.00", 0)));

        assertEquals(List.of(), ids(service.searchListings(new ListingService.SearchFilters())));
    }

    @Test
    void searchRefusesMinimumAboveMaximum() {
        ListingService.SearchFilters filters = new ListingService.SearchFilters();
        filters.minPrice = new BigDecimal("100");
        filters.maxPrice = new BigDecimal("50");

        InvalidListingException e = assertThrows(InvalidListingException.class,
            () -> service.searchListings(filters));
        assertEquals("Minimum price can't be more than the maximum price", e.getMessage());
    }

    @Test
    void searchRefusesNegativePriceAndZeroTimeWindow() {
        ListingService.SearchFilters negative = new ListingService.SearchFilters();
        negative.minPrice = new BigDecimal("-5");
        assertThrows(InvalidListingException.class, () -> service.searchListings(negative));

        ListingService.SearchFilters zero = new ListingService.SearchFilters();
        zero.endsWithinMinutes = 0;
        assertThrows(InvalidListingException.class, () -> service.searchListings(zero));
    }
}
