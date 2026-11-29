package edu.usc.team5.model;

/** One row of Tickets (one row per seat). */
public record Ticket(
        int ticketId,
        int listingId,
        int ownerId,
        Status status) {

    public enum Status { LISTED, TRANSFERRED, RETURNED }
}
