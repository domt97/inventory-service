package com.dotran.oms.inventory.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityRow;
import com.dotran.oms.inventory.application.dto.availability.StockKey;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockState;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.infrastructure.mapper.InventoryPersistenceMapper;
import com.dotran.oms.inventory.infrastructure.persistence.entity.InventoryEntity;
import com.dotran.oms.inventory.infrastructure.persistence.jpa.SpringDataInventoryRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static java.util.stream.Collectors.toList;

@PersistenceAdapter
@RequiredArgsConstructor
public class InventoryPersistenceAdapter implements InventoryRepository {

    /**
     * Public for the query-plan test. Index: uk_inventory_store_sku. The number is cut here, so an exact stock figure never
     * leaves the database for a cart (BR-CAT-04).
     */
    public static final String AVAILABILITY = """
            SELECT i.store_id, i.sku, i.store_product_id, i.status,
                   LEAST(GREATEST(i.quantity - i.reserved_quantity, 0), %d) AS available
            FROM unnest(CAST(? AS uuid[]), CAST(? AS uuid[]), CAST(? AS text[])) AS r(merchant_id, store_id, sku)
            JOIN inventories i ON i.store_id = r.store_id AND i.sku = r.sku AND i.merchant_id = r.merchant_id
            """.formatted(AvailabilityRow.MAX_AVAILABLE);

    private final SpringDataInventoryRepository springDataInventoryRepository;
    private final InventoryPersistenceMapper mapper;
    private final EntityManager entityManager;
    private final JdbcTemplate jdbc;


    @Override
    public Inventory create(Inventory inventory) {
        InventoryEntity entity = mapper.fromInventory(inventory);

        InventoryEntity savedInventory = springDataInventoryRepository.saveAndFlush(entity);

        return mapper.fromEntity(savedInventory);
    }

    @Override
    public Inventory update(Inventory inventory) {
        InventoryEntity inventoryEntity = springDataInventoryRepository
                .findById(inventory.getId().getValue())
                .orElseThrow(() -> new NotFoundException("Inventory not found"));

        mapper.updateInventory(inventory, inventoryEntity);
        InventoryEntity savedInventory = springDataInventoryRepository.saveAndFlush(inventoryEntity);

        return mapper.fromEntity(savedInventory);
    }

    @Override
    public List<Inventory> updateBatch(List<Inventory> inventories) {
        Map<UUID, Inventory> inventoryMap = inventories
                .stream()
                .collect(Collectors.toMap(i -> i.getId().getValue(), Function.identity()));

        List<InventoryEntity> inventoryEntityList = springDataInventoryRepository
                .findAllById(inventoryMap.keySet());

        Set<UUID> foundIds = inventoryEntityList.stream()
                .map(InventoryEntity::getId)
                .collect(Collectors.toSet());

        if (!foundIds.equals(inventoryMap.keySet())) {
            Set<UUID> missingIds = new HashSet<>(inventoryMap.keySet());

            missingIds.removeAll(foundIds);

            throw new IllegalStateException("Inventory not found: " + missingIds);
        }

        for (InventoryEntity inventoryEntity : inventoryEntityList) {
            Inventory inventory = inventoryMap.get(inventoryEntity.getId());
            mapper.updateInventory(inventory, inventoryEntity);
        }

        List<InventoryEntity> savedInventoryEntities = springDataInventoryRepository
                .saveAll(inventoryEntityList);

        return savedInventoryEntities
                .stream()
                .map(mapper::fromEntity)
                .collect(toList());
    }

    @Override
    public List<Inventory> createBatch(List<Inventory> inventories) {
        List<InventoryEntity> inventoryEntityList = inventories
                .stream()
                .map(mapper::fromInventory)
                .collect(toList());

        List<InventoryEntity> savedInventoryEntities = springDataInventoryRepository
                .saveAllAndFlush(inventoryEntityList);

        return savedInventoryEntities
                .stream()
                .map(mapper::fromEntity)
                .collect(toList());
    }

    @Override
    public Optional<Inventory> getById(InventoryId inventoryId) {
        return springDataInventoryRepository
                .findById(inventoryId.getValue())
                .map(mapper::fromEntity);
    }

    @Override
    public Optional<Inventory> getByIdAndMerchantAndStore(InventoryId inventoryId, MerchantId merchantId, StoreId storeId) {
        return springDataInventoryRepository.findByIdAndMerchantIdAndStoreId(inventoryId.getValue(),
                merchantId.getValue(), storeId.getValue()).map(mapper::fromEntity);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Inventory reload(InventoryId inventoryId, MerchantId merchantId, StoreId storeId) {
        InventoryEntity entity = springDataInventoryRepository.findByIdAndMerchantIdAndStoreId(inventoryId.getValue(),
                merchantId.getValue(), storeId.getValue()).orElseThrow(InventoryNotFoundException::new);
        entityManager.refresh(entity);

        return mapper.fromEntity(entity);
    }

    @Override
    public List<Inventory> getByMerchantStoreAndProduct(MerchantId merchantId, StoreId storeId, ProductId productId) {
        return springDataInventoryRepository.findAllByMerchantIdAndStoreIdAndStoreProductIdOrderBySku(
                merchantId.getValue(), storeId.getValue(), productId.getValue())
                .stream().map(mapper::fromEntity).toList();
    }

    @Override
    public List<Inventory> getAllById(Collection<InventoryId> inventoryIds) {
        return springDataInventoryRepository
                .findAllById(inventoryIds.stream().map(InventoryId::getValue).toList())
                .stream()
                .map(mapper::fromEntity)
                .collect(toList());
    }

    @Override
    public List<Inventory> getByProductId(ProductId productId) {
        return springDataInventoryRepository
                .findAllByStoreProductId(productId.getValue())
                .stream()
                .map(mapper::fromEntity)
                .collect(toList());
    }

    @Override
    public List<Inventory> getByStoreIdAndSKUs(StoreId storeId, List<SKU> skus) {
        return springDataInventoryRepository
                .findAllByStoreIdAndSkuIn(storeId.getValue(),
                        skus.stream().map(SKU::getValue).toList())
                .stream()
                .map(mapper::fromEntity)
                .collect(toList());
    }

    @Override
    public List<Inventory> getByMerchantStoreAndSkus(MerchantId merchantId, StoreId storeId, Collection<SKU> skus) {
        if (skus.isEmpty()) {
            return List.of();
        }
        return springDataInventoryRepository
                .findAllByMerchantIdAndStoreIdAndSkuIn(merchantId.getValue(), storeId.getValue(),
                        skus.stream().map(SKU::getValue).distinct().toList())
                .stream()
                .map(mapper::fromEntity)
                .toList();
    }

    @Override
    public int reserve(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, long quantity) {
        return springDataInventoryRepository.reserve(inventoryId.getValue(), merchantId.getValue(),
                storeId.getValue(), quantity);
    }

    @Override
    public List<StockState> getStockStates(Collection<InventoryId> inventoryIds) {
        if (inventoryIds.isEmpty()) {
            return List.of();
        }
        return springDataInventoryRepository
                .findStockStates(inventoryIds.stream().map(InventoryId::getValue).distinct().toList())
                .stream()
                .map(v -> new StockState(InventoryId.of(v.getId()), InventoryStatus.valueOf(v.getStatus()),
                        v.getAvailable()))
                .toList();
    }

    /** Plain JDBC: no entity is loaded, and Hibernate's show_sql would print the query of every cart page. */
    @Override
    public List<AvailabilityRow> findAvailability(List<StockKey> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(AVAILABILITY);
            // Arrays made by the driver, never a joined "{…}" literal: a code may hold a comma, a quote, a brace or be NULL.
            statement.setArray(1, connection.createArrayOf("uuid",
                    keys.stream().map(k -> k.merchantId().getValue()).toArray()));
            statement.setArray(2, connection.createArrayOf("uuid",
                    keys.stream().map(k -> k.storeId().getValue()).toArray()));
            statement.setArray(3, connection.createArrayOf("text", keys.stream().map(k -> k.sku().getValue()).toArray()));
            return statement;
        }, (rs, i) -> new AvailabilityRow(rs.getObject("store_id", UUID.class), rs.getString("sku"),
                rs.getObject("store_product_id", UUID.class), InventoryStatus.valueOf(rs.getString("status")),
                rs.getInt("available")));
    }

    @Override
    public int confirm(InventoryId inventoryId, Long quantity) {
        return springDataInventoryRepository.confirm(inventoryId.getValue(), quantity);
    }

    @Override
    public int release(InventoryId inventoryId, Long quantity) {
        return springDataInventoryRepository.release(inventoryId.getValue(), quantity);
    }

    @Override
    public int stockIn(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, Long quantity) {
        return springDataInventoryRepository.stockIn(inventoryId.getValue(), merchantId.getValue(), storeId.getValue(), quantity);
    }

    @Override
    public int stockOut(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, Long quantity) {
        return springDataInventoryRepository.stockOut(inventoryId.getValue(), merchantId.getValue(), storeId.getValue(), quantity);
    }

    @Override
    public int insertIfAbsent(Inventory inventory) {
        return springDataInventoryRepository.insertIfAbsent(inventory.getId().getValue(), inventory.getMerchantId().getValue(),
                inventory.getStoreId().getValue(), inventory.getProductId().getValue(), inventory.getSku().getValue(),
                inventory.getStatus().name());
    }

    @Override
    public int updateStatus(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, ProductId productId,
                            InventoryStatus status) {
        return springDataInventoryRepository.updateStatus(inventoryId.getValue(), merchantId.getValue(), storeId.getValue(),
                productId.getValue(), status.name());
    }
}
