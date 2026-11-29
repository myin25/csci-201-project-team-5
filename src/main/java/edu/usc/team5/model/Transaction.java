package edu.usc.team5.model;

import java.math.BigDecimal;
import java.time.Instant;

/** One row of Transactions (at most one per listing). */
public record Transaction(
        int transactionId,
        int listingId,
        int buyerId,
        int sellerId,
        BigDecimal amount,
        PaymentStatus paymentStatus,
        Instant createdAt) {

    public enum PaymentStatus { PENDING, COMPLETED, FAILED }
}
