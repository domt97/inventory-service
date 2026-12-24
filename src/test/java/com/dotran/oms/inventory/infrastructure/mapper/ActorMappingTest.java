package com.dotran.oms.inventory.infrastructure.mapper;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.common.mapper.InternalIdMapperImpl;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.inventory.infrastructure.persistence.entity.StockMovementEntity;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.AdjustStockRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.StockAdjustmentRequest;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapper;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapperImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The real MapStruct mappers: a target they do not map is only a compiler warning, and the actor would be lost. */
@DisplayName("Actor and adjustment mapping (real mappers)")
class ActorMappingTest {

    private static final UserId ACTOR = UserId.of("kc-lan");
    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private final UUID inventory = UUID.randomUUID();
    private final UUID reference = UUID.randomUUID();

    private static <T> T withIds(T mapper) {
        ReflectionTestUtils.setField(mapper, "idMapper", new InternalIdMapperImpl());
        return mapper;
    }

    private void assertComplete(AdjustStockCmd cmd) {
        assertThat(cmd).hasNoNullFieldsOrPropertiesExcept("idempotencyKey");
        assertThat(cmd.getActor()).isEqualTo(ACTOR);
        assertThat(cmd.getMerchantId()).isEqualTo(MerchantId.of(merchant));
        assertThat(cmd.getStoreId()).isEqualTo(StoreId.of(store));
        assertThat(cmd.getInventoryId()).isEqualTo(InventoryId.of(inventory));
        assertThat(cmd.getQuantity()).isEqualTo(12L);
        assertThat(cmd.getMovementType()).isEqualTo(StockMovementType.RECEIVE);
        assertThat(cmd.getReferenceType()).isEqualTo("MANUAL");
        assertThat(cmd.getReason()).isEqualTo("batch");
    }

    @Test
    @DisplayName("both adjust requests map every field of the command; only the new one has a key")
    void requests() {
        InventoryRestMapper mapper = withIds(new InventoryRestMapperImpl());

        UUID key = UUID.randomUUID();
        AdjustStockCmd scoped = mapper.toAdjustStockCmd(ACTOR, merchant, store, inventory, key, StockAdjustmentRequest.builder()
                .quantity(new BigDecimal("12")).movementType(StockMovementType.RECEIVE).referenceType("MANUAL")
                .referenceId(reference).reason("batch").build());
        AdjustStockCmd old = mapper.toAdjustStockCmd(ACTOR, inventory, AdjustStockRequest.builder().merchantId(merchant)
                .storeId(store).quantity(new BigDecimal("12")).movementType(StockMovementType.RECEIVE)
                .referenceType("MANUAL").referenceId(reference).reason("batch").build());

        assertComplete(scoped);
        assertComplete(old);
        assertThat(scoped.getIdempotencyKey()).isEqualTo(key);
        assertThat(old.getIdempotencyKey()).isNull();
    }

    @Test
    @DisplayName("a stored movement is read with its actor and key, and one without them stays without")
    void persistence() {
        StockMovementPersistenceMapper mapper = withIds(new StockMovementPersistenceMapperImpl());
        UUID key = UUID.randomUUID();
        StockMovementEntity entity = new StockMovementEntity();
        entity.setMerchantId(merchant);
        entity.setStoreId(store);
        entity.setInventoryId(inventory);
        entity.setReferenceId(reference);
        entity.setActorUserId("kc-lan");
        entity.setIdempotencyKey(key);

        StockMovement movement = mapper.fromEntity(entity);
        assertThat(movement.getActorUserId()).isEqualTo(ACTOR);
        assertThat(movement.getIdempotencyKey()).isEqualTo(key);
        assertThat(movement.getReferenceId().getValue()).isEqualTo(reference);

        StockMovement old = mapper.fromEntity(new StockMovementEntity());
        assertThat(old.getActorUserId()).isNull();
        assertThat(old.getIdempotencyKey()).isNull();
    }
}
