package edu.usc.team5.service;

import edu.usc.team5.dao.DatabaseManager;
import edu.usc.team5.model.Event;
import edu.usc.team5.model.Game;
import edu.usc.team5.model.Listing;
import edu.usc.team5.model.ListingStatus;
import edu.usc.team5.service.EventService.InvalidEventException;
import edu.usc.team5.service.EventService.NewEvent;
import edu.usc.team5.util.Clock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The rules for adding a game, and how events are put together for the calendar.
 * DatabaseManager is a mock, so no database is needed.
 */
class EventServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-30T18:00:00Z");
    private static final Instant NEXT_WEEK = NOW.plus(Duration.ofDays(7));

    private DatabaseManager db;
    private EventService service;

    @BeforeEach
    void setUp() throws Exception {
        Clock.setFixed(NOW);
        db = mock(DatabaseManager.class);
        when(db.getGamesByRange(any(), any())).thenReturn(List.of());
        service = new EventService(db);
    }

    @AfterEach
    void resetClock() {
        Clock.reset();
    }

    private static NewEvent event(String opponent, Instant date, String location, String description) {
        NewEvent e = new NewEvent();
        e.opponent = opponent;
        e.gameDate = date;
        e.location = location;
        e.description = description;
        return e;
    }

    private static Listing listing(int id, int gameId, String price, ListingStatus status, Instant end) {
        BigDecimal p = new BigDecimal(price);
        return new Listing(id, 7, gameId, "25", "10", 2, p, p, null, NOW.minusSeconds(60), end, status);
    }

    // ---------------------------------------------------------------- create: accepted

    @Test
    void validGameIsSavedTrimmed() throws Exception {
        when(db.createGame("UCLA", NEXT_WEEK, "LA Memorial Coliseum", "Rivalry game")).thenReturn(12);

        int id = service.createEvent(event("  UCLA ", NEXT_WEEK, " LA Memorial Coliseum ", " Rivalry game "));

        assertEquals(12, id);
        verify(db).createGame("UCLA", NEXT_WEEK, "LA Memorial Coliseum", "Rivalry game");
    }

    @Test
    void blankDescriptionIsSavedAsNull() throws Exception {
        service.createEvent(event("UCLA", NEXT_WEEK, "Coliseum", "   "));
        verify(db).createGame("UCLA", NEXT_WEEK, "Coliseum", null);
    }

    // ---------------------------------------------------------------- create: refused

    private void assertRefused(NewEvent input, String message) throws Exception {
        InvalidEventException e = assertThrows(InvalidEventException.class, () -> service.createEvent(input));
        assertEquals(message, e.getMessage());
        verify(db, never()).createGame(anyString(), any(), anyString(), any());
    }

    @Test
    void missingBodyIsRefused() throws Exception {
        assertRefused(null, "Please fill in the game details");
    }

    @Test
    void blankOpponentIsRefused() throws Exception {
        assertRefused(event("   ", NEXT_WEEK, "Coliseum", null), "Opponent is required");
    }

    @Test
    void longOpponentIsRefused() throws Exception {
        assertRefused(event("x".repeat(101), NEXT_WEEK, "Coliseum", null),
            "Opponent must be 100 characters or fewer");
    }

    @Test
    void opponentOfExactly100IsAllowed() throws Exception {
        service.createEvent(event("x".repeat(100), NEXT_WEEK, "Coliseum", null));
        verify(db).createGame("x".repeat(100), NEXT_WEEK, "Coliseum", null);
    }

    @Test
    void missingLocationIsRefused() throws Exception {
        assertRefused(event("UCLA", NEXT_WEEK, null, null), "Location is required");
    }

    @Test
    void longLocationIsRefused() throws Exception {
        assertRefused(event("UCLA", NEXT_WEEK, "y".repeat(101), null),
            "Location must be 100 characters or fewer");
    }

    @Test
    void longDescriptionIsRefused() throws Exception {
        assertRefused(event("UCLA", NEXT_WEEK, "Coliseum", "z".repeat(1001)),
            "Description must be 1000 characters or fewer");
    }

    @Test
    void missingDateIsRefused() throws Exception {
        assertRefused(event("UCLA", null, "Coliseum", null), "Game date and time are required");
    }

    @Test
    void pastDateIsRefused() throws Exception {
        assertRefused(event("UCLA", NOW.minusSeconds(1), "Coliseum", null), "The game must be in the future");
    }

    @Test
    void dateExactlyNowIsRefused() throws Exception {
        assertRefused(event("UCLA", NOW, "Coliseum", null), "The game must be in the future");
    }

    @Test
    void sameOpponentAtSameKickoffIsRefused() throws Exception {
        when(db.getGamesByRange(NEXT_WEEK, NEXT_WEEK.plusSeconds(1)))
            .thenReturn(List.of(new Game(5, "ucla", NEXT_WEEK, "Coliseum", null)));
        assertRefused(event("UCLA", NEXT_WEEK, "Coliseum", null), "That game is already on the calendar");
    }

    @Test
    void differentOpponentAtSameKickoffIsAllowed() throws Exception {
        when(db.getGamesByRange(NEXT_WEEK, NEXT_WEEK.plusSeconds(1)))
            .thenReturn(List.of(new Game(5, "Stanford", NEXT_WEEK, "Palo Alto", null)));
        service.createEvent(event("UCLA", NEXT_WEEK, "Coliseum", null));
        verify(db).createGame("UCLA", NEXT_WEEK, "Coliseum", null);
    }

    // ---------------------------------------------------------------- read

    @Test
    void missingGameGivesEmpty() throws Exception {
        when(db.getGameById(99)).thenReturn(Optional.empty());
        assertTrue(service.getEvent(99).isEmpty());
        verify(db, never()).getListingsByGame(anyInt());
    }

    @Test
    void eventCountsOnlyOpenListingsAndFindsLowestPrice() throws Exception {
        Game game = new Game(3, "UCLA", NEXT_WEEK, "Coliseum", null);
        when(db.getGameById(3)).thenReturn(Optional.of(game));
        when(db.getListingsByGame(3)).thenReturn(List.of(
            listing(1, 3, "80.00", ListingStatus.ACTIVE, NOW.plusSeconds(3600)),
            listing(2, 3, "45.50", ListingStatus.ACTIVE, NOW.plusSeconds(7200)),
            listing(3, 3, "10.00", ListingStatus.SOLD, NOW.plusSeconds(3600)),       // sold: not open
            listing(4, 3, "5.00", ListingStatus.ACTIVE, NOW.minusSeconds(1))));       // clock ran out

        Event event = service.getEvent(3).orElseThrow();

        assertEquals(4, event.getListings().size());
        assertEquals(2, event.getActiveListingCount());
        assertEquals(new BigDecimal("45.50"), event.getLowestActivePrice());
    }

    @Test
    void eventWithNoOpenListingsHasNoLowestPrice() throws Exception {
        Game game = new Game(3, "UCLA", NEXT_WEEK, "Coliseum", null);
        when(db.getGameById(3)).thenReturn(Optional.of(game));
        when(db.getListingsByGame(3)).thenReturn(List.of());
        Event event = service.getEvent(3).orElseThrow();
        assertEquals(0, event.getActiveListingCount());
        assertNull(event.getLowestActivePrice());
    }

    @Test
    void monthIsCutAtMidnightUscTimeNotUtc() throws Exception {
        service.getEventsInMonth(YearMonth.of(2026, 12));
        // Dec 1 00:00 Pacific (PST, UTC-8) to Jan 1 00:00 Pacific
        verify(db).getGamesByRange(Instant.parse("2026-12-01T08:00:00Z"), Instant.parse("2027-01-01T08:00:00Z"));
    }

    @Test
    void monthHandlesDaylightSavingTime() throws Exception {
        service.getEventsInMonth(YearMonth.of(2026, 9));
        // Sep 1 00:00 Pacific (PDT, UTC-7) to Oct 1 00:00 Pacific
        verify(db).getGamesByRange(Instant.parse("2026-09-01T07:00:00Z"), Instant.parse("2026-10-01T07:00:00Z"));
    }

    @Test
    void monthEventsComeWithTheirListings() throws Exception {
        Game a = new Game(1, "UCLA", NEXT_WEEK, "Coliseum", null);
        Game b = new Game(2, "Stanford", NEXT_WEEK.plus(Duration.ofDays(1)), "Palo Alto", null);
        when(db.getGamesByRange(any(), any())).thenReturn(List.of(a, b));
        when(db.getListingsByGame(1)).thenReturn(List.of(listing(1, 1, "50.00", ListingStatus.ACTIVE, NOW.plusSeconds(60))));
        when(db.getListingsByGame(2)).thenReturn(List.of());

        List<Event> events = service.getEventsInMonth(YearMonth.of(2026, 12));

        assertEquals(2, events.size());
        assertEquals("UCLA", events.get(0).getGame().opponent());
        assertEquals(1, events.get(0).getActiveListingCount());
        assertEquals(0, events.get(1).getActiveListingCount());
    }
}
