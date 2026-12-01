package edu.usc.team5.model;

import java.time.Instant;

/** One row of EmailVerifications. userId is null until the account exists. */
public record EmailVerification(
        int verificationId,
        String email,
        Integer userId,
        String tokenHash,
        Type type,
        int attempts,
        Instant expiresAt,
        Instant usedAt) {

    public enum Type { SIGNUP, PASSWORD_RESET }
}
