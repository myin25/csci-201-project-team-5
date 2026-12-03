package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.ListingService.NewListing;
import edu.usc.team5.service.ListingService.InvalidListingException;
import edu.usc.team5.util.Clock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ListingServiceTest {

    private static final Instant NOW =
        Instant.parse("2026-12-02T18:00:00Z");

    private static final int SELLER_ID = 7;
    private static final int GAME_ID = 3;

    private DatabaseManager db;
    private ListingService service;

    @BeforeEach
    void setUp() throws Exception {
        Clock.setFixed(NOW);

        db = mock(DatabaseManager.class);
        service = new ListingService(db);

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

    @AfterEach
    void resetClock() {
        Clock.reset();
    }

    private NewListing validListing() {
        NewListing input = new NewListing();

        input.gameId = GAME_ID;
        input.section = "101";
        input.seatRow = "A";
        input.quantity = 2;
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

        ArgumentCaptor<Listing> captor =
            ArgumentCaptor.forClass(Listing.class);

        verify(db).createListing(captor.capture());

        Listing saved = captor.getValue();

        assertEquals(SELLER_ID, saved.getSellerId());
        assertEquals(GAME_ID, saved.getGameId());
        assertEquals("101", saved.getSection());
        assertEquals("A", saved.getSeatRow());
        assertEquals(2, saved.getQuantity());
        assertEquals(new BigDecimal("50.00"),
            saved.getStartingPrice());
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
            "Quantity must be between 1 and 10");
    }

    @Test
    void excessiveQuantityIsRefused() throws Exception {
        NewListing input = validListing();
        input.quantity = 11;

        assertRefused(input,
            "Quantity must be between 1 and 10");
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
        input.startingPrice = new BigDecimal("10000.01");

        assertRefused(input, "Invalid starting price");
    }

    @Test
    void auctionShorterThanFiveMinutesIsRefused() throws Exception {
        NewListing input = validListing();
        input.endTime = NOW.plusSeconds(299);

        assertRefused(input,
            "Auction must last at least 5 minutes "
            + "and end no later than kickoff");
    }

    @Test
    void auctionEndingAfterKickoffIsRefused() throws Exception {
        NewListing input = validListing();
        input.endTime = NOW.plusSeconds(86401);

        assertRefused(input,
            "Auction must last at least 5 minutes "
            + "and end no later than kickoff");
    }
}

