package edu.usc.team5.model;

import java.time.Instant;

/**
 * One row of the Notifications table. This is also the JSON the browser receives.
 *
 * @param listingId the listing it is about, or null
 * @param read      false until the user opens it or marks it read
 */
public record Notification(long notificationId, int userId, Integer listingId, NotificationType type,
                           String message, boolean read, Instant createdAt) {
}
