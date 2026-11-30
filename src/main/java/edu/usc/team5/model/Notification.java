package edu.usc.team5.model;

import java.time.Instant;

/** One row of Notifications. */
public record Notification(
        long notificationId,
        int userId,
        String message,
        NotificationType type,
        boolean read,
        Instant createdAt) {
}
