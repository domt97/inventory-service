package com.dotran.oms.inventory.infrastructure.rest.mapper;

import com.dotran.oms.inventory.application.dto.StockMovementCursor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * The opaque {@code after} cursor: base64url (no padding) of {@code createdAt|id}. Clients must not build or read it; its
 * format may change.
 */
public final class StockMovementCursorCodec {

    private static final int MAX_LENGTH = 100;

    private StockMovementCursorCodec() {
    }

    public static String encode(StockMovementCursor cursor) {
        if (cursor == null) {
            return null;
        }
        String raw = cursor.createdAt() + "|" + cursor.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Empty for anything this codec did not write. */
    public static Optional<StockMovementCursor> decode(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 2) {
                return Optional.empty();
            }
            StockMovementCursor cursor = new StockMovementCursor(Instant.parse(parts[0]), Long.parseLong(parts[1]));
            // Only the exact text: this also keeps out instants that Postgres cannot store.
            return value.equals(encode(cursor)) && cursor.id() > 0 && inRange(cursor.createdAt())
                    ? Optional.of(cursor) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static boolean inRange(Instant createdAt) {
        return createdAt.isAfter(Instant.EPOCH) && createdAt.isBefore(Instant.parse("9999-01-01T00:00:00Z"));
    }
}
