package edu.usc.team5.model;

/**
 * Payment state of one sale, mirroring the Transactions.payment_status column.
 *
 * <p>The row is written PENDING, inside the same transaction that closes the auction, before
 * any money moves. It then becomes COMPLETED if the winner's balance covered the price or
 * FAILED if it did not. Writing PENDING first means that if the app dies mid-close there is
 * still a record that the auction was settled, instead of a sale with no trace.
 */
public enum PaymentStatus {
    PENDING,
    COMPLETED,
    FAILED
}
