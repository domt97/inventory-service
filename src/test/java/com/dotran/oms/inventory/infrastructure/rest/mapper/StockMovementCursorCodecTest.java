package com.dotran.oms.inventory.infrastructure.rest.mapper;

import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("StockMovementCursorCodec")
class StockMovementCursorCodecTest {

    @Test
    @DisplayName("keeps the instant to the microsecond and the id; no cursor stays none")
    void roundTrip() {
        for (String at : new String[]{"2026-12-24T08:00:00.123456Z", "2026-12-24T08:00:00Z"}) {
            StockMovementCursor cursor = new StockMovementCursor(Instant.parse(at), 240);
            assertThat(StockMovementCursorCodec.decode(StockMovementCursorCodec.encode(cursor))).contains(cursor);
        }
        assertThat(StockMovementCursorCodec.encode(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "2026-12-24T08:00:00Z|1|2", "2026-12-24T08:00:00Z", "yesterday|1",
            "2026-12-24T08:00:00Z|abc", "2026-12-24T08:00:00Z|-1", "2026-12-24T08:00:00Z|0", "2026-12-24T08:00:00Z|007",
            "+1000000000-12-31T23:59:59.999999999Z|1", "-1000000000-01-01T00:00:00Z|1"})
    @DisplayName("anything else is refused, also instants Postgres cannot store")
    void refuses(String raw) {
        assertThat(StockMovementCursorCodec.decode(Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8)))).isEmpty();
        assertThat(StockMovementCursorCodec.decode("!" + raw)).isEmpty();
        assertThat(StockMovementCursorCodec.decode("A".repeat(101))).isEmpty();
        assertThat(StockMovementCursorCodec.decode(null)).isEmpty();
    }
}
