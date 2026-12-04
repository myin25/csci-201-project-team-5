package edu.usc.team5.dao;

import java.math.BigDecimal;

/**
 * Thrown by {@link UserDAO} when a withdrawal is larger than the money the user is free to take
 * out. Unchecked so it passes through {@code Db.inTransaction}, which then rolls back.
 */
public class InsufficientFundsException extends RuntimeException {

    private final BigDecimal available;

    public InsufficientFundsException(BigDecimal available) {
        super("Insufficient available funds");
        this.available = available;
    }

    /** Balance minus money held for auctions the user is currently winning. */
    public BigDecimal getAvailable() {
        return available;
    }
}
