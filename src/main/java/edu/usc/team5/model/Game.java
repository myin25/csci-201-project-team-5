package edu.usc.team5.model;

import java.time.Instant;

/** One row of Games. */
public record Game(
        int gameId,
        String opponent,
        Instant gameDate,
        String location,
        String description) {
}
