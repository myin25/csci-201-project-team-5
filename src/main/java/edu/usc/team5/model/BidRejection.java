package edu.usc.team5.model;

/**
 * Why a bid was turned down, and the message the bidder sees.
 *
 * Every rejection here is an expected outcome of a race, not a bug: by the time a bid reaches
 * the server someone else may have bid higher, or the clock may have run out. Keeping the
 * reasons in one enum means the HTTP layer, the WebSocket layer and the tests all name them the
 * same way.
 *
 * <p>Each reason carries the HTTP status the frontend reacts to: 409 Conflict means "the
 * auction moved on, refresh and try again", 403 means "you are not allowed to bid here", 400
 * means "your input was wrong". The status is a plain int so that {@code model} stays free of
 * servlet imports; {@code BidServlet.reject} turns it into an
 * {@link edu.usc.team5.servlet.ApiException}.
 */
public enum BidRejection {

    /** No listing with that id (or it was deleted). */
    NO_SUCH_LISTING(404, "That listing no longer exists"),

    /** The auction is SOLD, EXPIRED or CANCELLED. */
    AUCTION_CLOSED(409, "This auction has already closed"),

    /** Still ACTIVE in the database, but the end time has passed; the closer job will catch up. */
    AUCTION_ENDED(409, "This auction has ended"),

    /** A seller bidding on their own tickets. */
    OWN_LISTING(403, "You cannot bid on your own listing"),

    UNVERIFIED(403, "Verify your USC email before bidding"),

    INVALID_LISTING_QUANTITY(409, "This listing cannot accept bids because it contains multiple tickets"),

    /** Not a number, negative, zero, over the price cap, or more than two decimal places. */
    INVALID_AMOUNT(400, "Enter a bid amount like 55.50"),

    /** Lost the race: someone else is already at or above this amount. */
    TOO_LOW(409, "Someone has already bid that much or more"),

    /** The bidder's balance would not cover the bid. */
    INSUFFICIENT_BALANCE(409, "Your available balance is too low for that bid"),

    /** The auction is at its bidder limit and this user is in the waiting queue. */
    NOT_ADMITTED(403, "This auction is full. You are in the waiting queue"),

    /** Already winning. Bidding against yourself would only raise the price they pay. */
    ALREADY_WINNING(409, "You are already the highest bidder"),

    /** One ticket per game: this user already holds a ticket for this game. */
    ALREADY_HAS_TICKET(403, "You already have a ticket for this game"),

    ALREADY_LEADS_FOR_GAME(409, "You are already winning another auction for this game");

    private final int status;
    private final String message;

    BidRejection(int status, String message) {
        this.status = status;
        this.message = message;
    }

    /** HTTP status for this reason. */
    public int getStatus() { return status; }

    /** The sentence shown to the bidder. Written for a student, not a developer. */
    public String getMessage() { return message; }
}
