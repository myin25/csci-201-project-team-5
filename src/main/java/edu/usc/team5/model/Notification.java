package edu.usc.team5.model;

import java.time.Instant;

/** One row of Notifications. */
public record Notification(
        long notificationId,
        int userId,
        String message,
        Type type,
        boolean read,
        Instant createdAt) {

    public enum Type { OUTBID, WON, SOLD, EXPIRED, QUEUE_ADMITTED }
}
