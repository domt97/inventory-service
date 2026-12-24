package com.dotran.oms.inventory.application.dto;

import java.time.Instant;
import java.util.Objects;

/**
 * Where the next page of movements starts: the last row's {@code created_at} as read from the database, and its id for rows
 * of the same instant. Not the id alone: the sequence hands ids out in blocks per connection, so they do not follow time.
 */
public record StockMovementCursor(Instant createdAt, long id) {

    public StockMovementCursor {
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
