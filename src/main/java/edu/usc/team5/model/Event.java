package edu.usc.team5.model;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * One USC game on the calendar together with the ticket listings posted for it.
 *
 * <p>An Event is not its own table. It is a row of {@code Games} plus every row of
 * {@code Listings} with that {@code game_id}, put together by
 * {@link edu.usc.team5.service.EventService}. Keeping it out of the schema means nothing
 * else had to change to add it.
 */
public final class Event {

    private final Game game;
    private final List<Listing> listings;

    public Event(Game game, List<Listing> listings) {
        if (game == null) {
            throw new IllegalArgumentException("An event needs a game");
        }
        this.game = game;
        if (listings == null) {
            this.listings = List.of();
        } else {
            this.listings = List.copyOf(listings);
        }
    }

    public Game getGame() { return game; }

    /** Every listing for this game, in any status. */
    public List<Listing> getListings() { return listings; }

    /** Listings people can still bid on: ACTIVE and not past their end time. */
    public List<Listing> getActiveListings() {
        List<Listing> active = new ArrayList<>();
        for (Listing listing : listings) {
            if (listing.isActive()) {
                active.add(listing);
            }
        }
        return active;
    }

    public int getActiveListingCount() {
        return getActiveListings().size();
    }

    /** The cheapest current price among active listings, or null when there are none. */
    public BigDecimal getLowestActivePrice() {
        BigDecimal lowest = null;
        for (Listing listing : getActiveListings()) {
            BigDecimal price = listing.getCurrentPrice();
            if (lowest == null || price.compareTo(lowest) < 0) {
                lowest = price;
            }
        }
        return lowest;
    }
}
