package edu.usc.team5.model;

import java.math.BigDecimal;
import java.time.Instant;

/** One row of Users. */
public record User(
        int userId,
        String username,
        String email,
        String passwordHash,
        String firstName,
        String lastName,
        String profilePicUrl,
        boolean verified,
        Role role,
        BigDecimal balance,
        Instant lastLogin,
        Instant createdAt) {

    public enum Role { USER, ADMIN }
}
