package com.dotran.oms.inventory.application.service.access;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.inventory.application.metrics.StockAccessMetrics;
import com.dotran.oms.inventory.application.repository.MemberAccessRepository;
import com.dotran.oms.inventory.domain.enums.MemberRole;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StockAccessGuard (BR-USR-06)")
class StockAccessGuardTest {

    private final UserId actor = UserId.of("kc-lan");
    private final MerchantId merchant = MerchantId.of(UUID.randomUUID());
    private final StoreId store = StoreId.of(UUID.randomUUID());

    @Mock private MemberAccessRepository members;
    @Mock private StockAccessMetrics metrics;
    @InjectMocks private StockAccessGuard guard;

    @ParameterizedTest
    @EnumSource(MemberRole.class)
    @DisplayName("every role holding the store reads")
    void readers(MemberRole role) {
        when(members.activeRole(actor, merchant, store)).thenReturn(Optional.of(role));

        assertThatCode(() -> guard.requireReader(actor, merchant, store)).doesNotThrowAnyException();
        verifyNoInteractions(metrics);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"OWNER", "MANAGER"})
    @DisplayName("OWNER and MANAGER holding the store adjust")
    void editors(MemberRole role) {
        when(members.activeRole(actor, merchant, store)).thenReturn(Optional.of(role));

        assertThatCode(() -> guard.requireEditor(actor, merchant, store)).doesNotThrowAnyException();
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("STAFF holding the store may not adjust: 403, counted")
    void staffMayNotAdjust() {
        when(members.activeRole(actor, merchant, store)).thenReturn(Optional.of(MemberRole.STAFF));

        assertThatThrownBy(() -> guard.requireEditor(actor, merchant, store)).isInstanceOf(ForbiddenException.class);
        verify(metrics).forbidden();
        verifyNoMoreInteractions(metrics);
    }

    @Test
    @DisplayName("no active membership covering the store: the 404 of a missing inventory, on reads and writes, counted")
    void outsiders() {
        when(members.activeRole(actor, merchant, store)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.requireReader(actor, merchant, store))
                .isInstanceOf(InventoryNotFoundException.class).hasMessage(new InventoryNotFoundException().getMessage());
        assertThatThrownBy(() -> guard.requireEditor(actor, merchant, store)).isInstanceOf(InventoryNotFoundException.class);
        verify(metrics, org.mockito.Mockito.times(2)).notFound();
        verifyNoMoreInteractions(metrics);
    }

    @Test
    @DisplayName("a command without an actor fails; it is never treated as an anonymous caller")
    void missingActor() {
        assertThatThrownBy(() -> guard.requireEditor(null, merchant, store)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> guard.requireReader(null, merchant, store)).isInstanceOf(NullPointerException.class);
        verifyNoInteractions(members);
    }
}
