# inventory-service — Inventory bounded context

Part of the OMS. System-wide map, rules and other services: **`oms-workspace`**
(https://github.com/domt97/oms-workspace — `CLAUDE.md`, `architecture/`). Read it before any change
that publishes/consumes events or depends on another service.

Cross-repo steps are workspace skills: `change-event`, `change-api`, `add-migration`, `add-aws-resource`. How much review a
change gets: workspace `CLAUDE.md` → *Review policy*. Branches, CI and oms-core releases in full: workspace
`architecture/delivery.md`.

## Owns

Stock truth per (store, SKU): quantity, reservations for orders, and an audit trail of every stock change.
Postgres DB `inventory`, schema `inventory`; no DynamoDB (merchant id arrives with `ProductCreated`). Port **8058**; health and metrics on
port **9058**.
Consumes `ProductCreated` and `ProductUpdated` (Kafka, through `SyncProductInventoryService`), the stock commands of
ADR 0006 `ReserveStock`, `ConfirmStockReservation`, `ReleaseStockReservation` (Kafka, sent by order-service's outbox
through `order-outbox-cdc`; consumers `ReserveStockConsumer`, `ConfirmStockReservationConsumer`, `ReleaseStockReservationConsumer`) and a
reservation-expire tick (EventBridge → SQS, every minute). Also `MerchantMemberChanged` (stores-service's memberships, ADR 0008)
into `merchant_member_access`, a local copy that decides who may read and change a store's stock (*Who may do what*).
Failed Kafka records go to `<topic>.DLT` (`KafkaErrorHandlingConfig`).
Publishes the stock replies of ADR 0006 (`StockReserved`, `StockReservationRejected`, `StockReservationConfirmed`,
`StockReservationConfirmationFailed`, `StockReservationReleased`, `StockReservationExpired`) through `outbox_events`;
published by the connector `inventory-outbox-cdc` (`development` repo, `docs/connectors.md`; insert-only publication,
heartbeat table `debezium_heartbeat`).

## Layout (`com.dotran.oms.inventory`)

| Layer | Package | Contains |
|-------|---------|----------|
| Domain (no Spring) | `domain/model` | `Inventory` (aggregate), `StockReservation` (aggregate), `StockReservationOrder` (order header, + `ReservationRejection`), `StockMovement` (audit entity) |
| | `domain/enums`, `exception` | `ReservationStatus`, `StockMovementType`, `InventoryStatus`, `ProductStatus`, `ProductSkuStatus`, `OrderReservationStatus`, `LineRejectionReason`, `OrderRejectionReason`, `MemberRole`; `InsufficientStockException`, `InvalidQuantityException`, `InvalidReservation*`, `InvalidCatalogEventException`, `CatalogOwnershipMismatchException`, `InventoryNotOrderableException`, `InvalidMovementTypeException`, `InvalidStockCommandException`, `StockCommandOwnershipMismatchException`, `InvalidMemberSnapshotException`, `MemberSnapshotMismatchException`, `InventoryNotFoundException`, `IdempotencyKeyReusedException` |
| Application | `application/usecase/{inventory,reservation,movement,access}` | Inbound ports `XxxUseCase` |
| | `application/service` | `@UseCase` implementations (flat package), `@Transactional` here; `service/access/StockAccessGuard` |
| | `application/command`, `dto`, `repository`, `jobs` | `XxxCmd`, `XxxDto`, outbound ports |
| | `application/event` | `StockReply` (reply payloads, plain values only), `OutboxMessage`, `StockReplyFactory` |
| | `application/metrics` | `MemberProjectionMetrics`, `StockAccessMetrics`, `AvailabilityMetrics` (outbound ports; Micrometer adapters in `infrastructure/metrics`) |
| | `application/config` | `@ConfigurationProperties` used by use cases (`ReservationExpiryProperties`, `ReservationProperties`, `AvailabilityProperties`) |
| Infrastructure | `infrastructure/rest/{api,internal,dto,mapper,exception}` | `StoreInventoryController` under `/v1/inventory/merchants/{merchantId}/stores/{storeId}`; `InventoryController` (the storefront read) under `/v1/inventory/inventories`; internal controllers under `/internal/v1/inventory/{inventories,availability}` (`@Hidden`); `InventoryExceptionHandler` |
| | `infrastructure/security` | `SecurityConfig` (oms-core `OmsSecurity`), `InternalAccess`, `InternalClientRule` (both copied from stores-service: change them together), `ManagementPortRequestMatcher`, `MicrometerSecurityDenialListener` |
| | `infrastructure/persistence/{entity,jpa}` | Adapters, entities, `SpringDataXxxRepository` (native SQL for stock updates) |
| | `infrastructure/message` (+ `dto`) | Kafka/SQS consumers = anti-corruption layer; external event and command DTOs live here, never in `domain`; `StockCommandMapping` (shared mapping of the stock commands) |

## Who may do what (ADR 0008, BR-USR-06)

- **Spring Security** through oms-core (`SecurityConfig`, `oms.security` in `application.yaml`): `/v1` **ENFORCE** (401 without a
  valid token) except one anonymous path, the storefront's `GET /v1/inventory/inventories/products/*` (the same one oms-gateway
  opens: change both together); `/internal`: `internal-mode: ENFORCE`, a service token (audience `oms-internal`) whose `azp` is named **for that path** in
  `app.security.internal-access` (`InternalAccess`: the create → `ops`, support; `availability` → `cart-service`), else 401, or 403 for
  another client and for a path without an entry; a new endpoint or caller is added there first; every other path denied (Swagger only with
  `oms.security.public-docs`, localdev; actuator only on the management port). The issuer and key URLs have no default outside
  `localdev`: without them the service does not start. `@CurrentUser UserId` in controllers.

  | Path | Who |
  |---|---|
  | `GET …/merchants/{merchantId}/stores/{storeId}/inventories/{inventoryId}`, `…/products/{productId}/inventories`, `…/inventories/{inventoryId}/stock-movements` | OWNER, or a MANAGER or STAFF holding the store (`requireReader`) |
  | `POST …/merchants/{merchantId}/stores/{storeId}/inventories/{inventoryId}/stock-adjustments` | OWNER, or a MANAGER holding the store (`requireEditor`) |

- **Every seller use case calls `StockAccessGuard` before it reads or writes any data.** Answers: 401 → request shape 400 → not a member or store not held 404 →
  STAFF adjusting 403 (also for an unknown inventory: it does not say whether the id exists) → no such row in this store 404 →
  key already used 409 (or a repeat's 200) → the domain's own 400 or 409. Every 404 is "Inventory not found".
- **A rejected body is never logged**: `InventoryExceptionHandler` logs the number of field errors only, because oms-core's line
  prints the value, here a seller's free text.
- **The guard lets an OWNER pass for any store id**: it does not know which store is whose. So every query behind it filters by
  merchant **and** store (`getByIdAndMerchantAndStore`, `getByMerchantStoreAndProduct`, `page`). A query by id alone would let
  any OWNER read or change another merchant's stock.
- The guard takes **no lock**: a removal counts once its snapshot is applied, and an adjust already past the guard still commits.
- It ignores the merchant's status (Q35 is open).
- **Who adjusted** is stored in `stock_movements.actor_user_id` (BR-USR-07), NULL for reservation movements and for rows older
  than the access check. No endpoint returns it.
- **The movement page** is ordered by `(created_at, id)`, newest first, `pageSize` 1..50 (default 20), opaque `after`, index
  `idx_stock_movement_inventory_created` (V8). Never page by id: `stock_movements_seq` hands each connection its own block of 20
  ids, so ids do not follow time.
- **An adjust counts once per `Idempotency-Key`** (BR-INV-12; a UUID, required on `…/stock-adjustments`, 400 without it), kept on its
  movement (`uk_stock_movement_idempotency_key`, V9: one key per inventory). The same key and content again: 200 with the current
  stock, nothing written. Other content: 409 `IDEMPOTENCY_KEY_REUSED`. A refusal leaves the key free. `AdjustStockService`
  refuses a command without a key (a wiring mistake); a new caller must pass one.
  - `AdjustStockService` **writes the movement before the stock rule and the stock**: "take out 10 of 10" repeated would otherwise be
    refused at 0. A second request with the key waits on the index for the first. Keep that order, and never write a key while
    holding an inventory row: that is what rules out a deadlock.
  - The stock is read again (`InventoryRepository.reload`, a refresh) after the insert and for the answer: the native updates bypass
    the persistence context, so a plain find returns the first read.
  - `created_at` is taken before the wait for the inventory row, so two adjustments at the same moment can be listed in another
    order than they were applied.
- **`internal-access` is checked only with ENFORCE**, in the code that builds the chain: a mistake, or the former
  `app.security.internal-clients`, stops a normal start and names the entry, never one with the switch `OMS_SECURITY_INTERNALMODE=OPEN`.
- **Error codes** (API: renaming one is BREAKING): 409 `IDEMPOTENCY_KEY_REUSED`, 409 `INSUFFICIENT_STOCK`, 503 `AVAILABILITY_BUSY` +
  `Retry-After: 1` (no permit for another cart read), 503 `STOCK_BUSY` +
  `Retry-After: 1` (`TransientDbFailures`, by SQL state: a lock wait, a cancelled statement, a deadlock, a passed deadline, or a connection that died under the transaction; for an adjust 3 s, 5 s
  and 10 s). `STOCK_BUSY` can come from **any** endpoint, and it does not promise that nothing was written: a commit that failed
  is unknown.

## The cart's read (`availability`, internal, ADR 0011)

`POST /internal/v1/inventory/availability` (`GetAvailabilityService`), for cart-service only: 1..10 stores, each once, each with at
least one code, 1..100 codes in all (400 otherwise). Per code `found`, `productId`, `orderable` (ACTIVE, BR-INV-08) and `available`.

- **Indicative** (BR-CRT-03): nothing is held, the reserve decides. An expired hold counts as reserved until the sweep releases it.
- `available` is cut to 0..99 **in the SQL**: the exact number never leaves the database (BR-CAT-04). Do not add it to the row or a log.
- One query (`InventoryPersistenceAdapter.AVAILABILITY`) on exact (merchant, store, code) keys: another merchant's store looks like
  no row. Codes are bound with `createArrayOf`, never a joined `"{…}"` literal: a code may hold a comma or a quote. A null, blank,
  > 100-character or NUL-containing code is `found = false` and never queried.
- **Never make this use case `@Transactional`**: it takes one of 4 permits (`app.availability`) before it opens its transaction, so a
  flood of cart pages holds at most 4 connections. No permit within 200 ms → 503 `AVAILABILITY_BUSY`. A slow query is cut off within
  about 2 s (503 `STOCK_BUSY`). It takes no row lock: it neither waits for a stock command nor makes one wait.

## Stock invariants — read before touching stock

- `available = quantity − reservedQuantity`; neither may go negative.
- Stock is changed with **atomic conditional SQL** in `SpringDataInventoryRepository`, e.g.
  `reserve`: `UPDATE ... SET reserved_quantity = reserved_quantity + :q WHERE id = :id AND merchant_id = :m AND store_id = :s
  AND status = 'ACTIVE' AND (quantity - reserved_quantity) >= :q`.
  The service checks the returned row count (`0` → a rejection, or `InsufficientStockException` for a manual adjust). The domain method
  (`Inventory.reserve()` etc.) validates first, but **the SQL guard is what prevents oversell** under concurrency.
  Keep this pattern for any new stock operation; do not load-modify-save quantities.
- `StockReservation` transitions: `RESERVED` → `CONFIRMED` | `RELEASED` | `EXPIRED`, and `CONFIRMED` → `RETURNED` (release with
  restock, BR-INV-03). `CANCELLED` is never used for a reservation. The hold TTL comes from `app.reservation.ttl` (15 min,
  BR-INV-02). The domain method states the rule; the **guarded UPDATE enforces it**: `markConfirmed` / `markExpired` /
  `markReleased` / `markReturned` run `UPDATE ... WHERE id = :id AND status = :from` per id (ascending) and return the ids
  that won. Change stock only for the winners. Never save a reservation status via load-modify-save.
- **Order header first** (`stock_reservation_orders`, ADR 0006, flow `order-stock-reservation.md`). Reserve, confirm and
  release each: `applyLocal` (`SET LOCAL lock_timeout` / `statement_timeout`), `insertIfAbsent` the header
  (`ON CONFLICT DO NOTHING`), then `lockForUpdate` it scoped by (order, merchant, store); empty → another merchant/store
  owns the order → `StockCommandOwnershipMismatchException` (contract error). Everything else is decided from the header
  and line statuses under that lock: a duplicate changes no stock and answers the current state (BR-INV-07); the
  duplicate check runs before the stale check; a confirm or release without header leaves a closed tombstone; the first
  release fixes `restock`. Business outcomes are **results** (`ReserveStockResult`, ...), contract errors throw
  (`InvalidStockCommandException`). The three transactions are bounded by `app.reservation.transaction-timeout-seconds`.
- **Lock order**: order header → reservation status updates by id ascending (release: the RESERVED ids, then the
  CONFIRMED ids — two disjoint sets) → inventory rows in Java `UUID.compareTo` order
  (`ReserveStockService` sorts lines; confirm and release use a `TreeMap` with the same comparator, one pass). The expiry
  takes only reservation → inventory and never the header. Java and Postgres order UUIDs differently, so any new
  multi-inventory locker must use the same Java comparator (not SQL `ORDER BY id ... FOR UPDATE`). Keep it, or deadlocks return.
- **Reserve is all or nothing** (≤ `max-lines` 100, BR-INV-11): missing row / other product → `UNKNOWN_SKU`, INACTIVE →
  `NOT_ORDERABLE`, short → `INSUFFICIENT_STOCK`; a guarded update lost at line *n* releases lines 1..n-1 in the same
  transaction and reads the reasons with `getStockStates`. The rejection is stored on the header (JSONB) for duplicates.
- **Movements for every hold change** (BR-INV-05): `RESERVE`, `SALE` (confirm), `RESERVE_RELEASE`, `RESERVE_EXPIRE`,
  `RETURN` (restock) are written by `StockMovementRepository.insertForReservations` (native `INSERT … SELECT` from the
  reservations in the required status, `reference_type = ORDER_ITEM`, `reference_id` = order item, `reservation_id` set,
  `ON CONFLICT (reservation_id, type) DO NOTHING`). Commands check the count and throw on a shortfall; the expiry only
  logs it. The hold types are refused by a manual adjust (`InvalidMovementTypeException`, 400); a manual `SALE` is allowed.
- **Replies go to the outbox in the same transaction, from one write point.** Reserve / confirm / release:
  `result = decide(cmd); outbox.saveAll(replyFactory.of(cmd, result)); return result` — every return publishes
  (duplicates and tombstones too, a new eventId each time, `causationId` = the command's eventId), every throw
  publishes nothing. The expiry publishes one `StockReservationExpired` per (order, merchant, store) after its
  movements; the expiry's reply mapping never throws (a database failure in `saveAll` still rolls that inventory back
  and the next tick retries it). `OutboxEventPersistenceAdapter` inserts the rows with `id = eventId` and **deletes
  them in the same transaction**: Debezium reads the INSERTs from the WAL, the table stays empty (ADR 0006).
  Payloads are plain JSON (`OutboxPayloadSerializer`: ISO instants, nulls written); never put typed ids in them.
  The six reply schemas, the three command schemas and `MerchantMemberChanged` are copied in `src/contractTest/resources/contracts/events` —
  keep them in sync.
- **The command consumers only map and call** (`ReserveStockConsumer`, `ConfirmStockReservationConsumer`,
  `ReleaseStockReservationConsumer`; groups `inventory-reserve-stock`, `inventory-confirm-stock-reservation`,
  `inventory-release-stock-reservation`). They are not `@Transactional`, read nothing, keep no state and never catch a
  use-case exception: idempotency is the order header's job (keyed on `orderId`, not on the command's `eventId`), a
  business outcome is a normal return (offset committed, reply in the outbox), every exception goes to the error
  handler. Rules of the mapping (`StockCommandMapping`):
  - `eventType` must equal the topic's message type, else `InvalidStockCommandException`: the three payloads overlap, so
    a release put on the confirm topic would otherwise be read as a confirm and deduct stock;
  - a missing id becomes a **null wrapper**, never `OrderId.of(null)` (the typed ids accept null and
    `StockCommandValidation` checks the wrapper only);
  - `quantity` is read as a `BigDecimal` and must be a whole number (Jackson would truncate `2.7` to 2 for a `long`;
    the decoder reads the JSON as a tree first, so a float passes through a double: `2.7` is refused, a fraction below
    double precision such as `2.00000000000000001` is read as 2);
    `restock` is read as an `Object` and must be a JSON boolean (Jackson would turn `1` or `"true"` into `true`);
  - the record key is not compared with `orderId` (correctness does not depend on partition order; the header lock does it).
  Jackson's other lenient readings are accepted and pinned by the `*CommandJsonTest` classes: an `occurredAt` number is
  epoch **seconds**, a 24-character base64 string is read as a UUID, `quantity` `"5"` is 5.
- **Command listener sizing**: `max.poll.records=5` on the three `@KafkaListener`s and
  `app.kafka.stock-commands.concurrency` (default 1). Worst case per poll: 5 × (20 s Hikari connection wait + 10 s
  transaction timeout + 15 s `socketTimeout` + 1 s) + one 60 s backoff = 290 s < `max.poll.interval.ms` (300 s, Kafka default), so a slow
  database does not cause a rebalance (an argument from the settings; a DLT publish to an unreachable broker is outside
  it: that record is retried, not lost). Raising the concurrency needs a larger pool: keep `3 × concurrency + 4` (2
  catalog listeners, the members listener, the expiry) `+ 4` (the cart reads' permits) `+ 3` (other REST, the health check) at most
  the Hikari pool (14): 1 is the most a pool of 14 allows. `ConnectionBudgetCheck` logs a WARN at startup when the real values,
  environment variables included, do not fit. Every connection counts against Postgres' `max_connections` (100 by default, for all services). With concurrency 1 a command that is being retried delays the other
  partitions of its topic on that instance. Re-check the sum when a timeout, the pool wait or the backoff changes.
- Expiry runs per inventory in its own transaction (`ExpireByInventoryTransaction`, `REQUIRES_NEW`) so one failure does not roll back others;
  `ExpireStockReservationService` catches any `RuntimeException` per inventory, logs `Reservation expiry failed for inventory {}` and continues
  (the rolled-back reservations stay `RESERVED` and are retried on the next tick; the SQS message is still acknowledged).
- **The expiry tick is only a signal; each sweep is bounded.** `ExpireStockReservationService` pages `RESERVED` rows past `expires_at`
  in `(expires_at, id)` order with a keyset cursor (`ExpiryCursor`, `batch-size` 500) and stops starting pages after `time-budget` (40 s);
  the rest waits for the next tick. The cursor only moves forward, so a failing inventory cannot block the rest of a run. The query keeps
  `status = 'RESERVED'` as a literal so the partial index `idx_stock_reservation_expiry` (V2) is used.
  `SqsReservationExpireConsumer` takes one tick at a time (`maxConcurrentMessages = 1`, visibility 90 s > time budget) and drops a tick older
  than `max-tick-age` (2 min) **only if this instance swept within `max-tick-age`** (fails open: missing/bad/future timestamp → run).
  There is no cross-instance lock: overlapping sweeps on two instances are safe because of the guarded `markExpired`. Settings live in
  `app.reservation-expiry` (`ReservationExpiryProperties`, validated at startup).
- `inventories` is unique on (store_id, sku).

## Catalog sync invariants (`SyncProductInventoryService`)

- **Version gate first.** Every `ProductCreated` (version 0) / `ProductUpdated` (version ≥ 1) transaction starts with the
  upsert on `product_catalog_versions` (`advance`). It applies the event only if the version is newer and merchant/store
  match, and its row lock serialises all work on one product. 0 rows → stale/duplicate (skip) or ownership mismatch
  (`CatalogOwnershipMismatchException` → DLT). Never move it after other reads or writes. (A `ProductCreated` without
  SKUs returns in the consumer before the gate; harmless.)
- **Status is only written by the guarded native `updateStatus`** (`… AND status <> :status`), rows in Java `UUID` order.
  Never save a loaded `Inventory` for this: it would overwrite quantities. The sync never writes quantities.
- New rows go through `insertIfAbsent` (`ON CONFLICT (store_id, sku) DO NOTHING`), sorted by SKU code.
- **Rows are never deleted** (reservations and movements reference them without FKs). Removed SKUs become INACTIVE.
- Status = orderable (BR-INV-08): `InventoryStatus.orderable(productStatus, skuStatus, present)`.
- Error handling is one `DefaultErrorHandler` bean for **every Kafka listener** (`KafkaErrorHandlingConfig`), with one
  exception for `MerchantMemberChanged` (*Member access projection*).
  Contract errors (`InvalidCatalogEventException`, `InvalidStockCommandException`, JSON errors,
  `DataIntegrityViolationException`) and ownership mismatches (`CatalogOwnershipMismatchException`,
  `StockCommandOwnershipMismatchException`) go to the DLT at once. Database connection failures are retried without
  limit (backoff up to 1 min), so an outage only delays events and commands. Other failures are retried 6 times (~35 s
  plus each attempt's own time) and then sent to the DLT — also the timeouts of a stock command (`lock_timeout` 55P03,
  `statement_timeout` 57014, the transaction deadline) and `InvalidReservationStateException` (a confirm or release
  that lost to the expiry: the retry answers from the new state; never make it not-retryable).
  **A cancelled statement (57014) is never a connection failure**: Spring JDBC translates SQLState class 57 to
  `DataAccessResourceFailureException` (seen on the outbox INSERT, which is plain JDBC, not Hibernate), so
  `isConnectionFailure` excludes 57014 by the cause chain (`StockCommandErrorClassificationIT`).
  **A connection that dies under a statement** (the pool's `socketTimeout`, 15 s, ends it) is a connection failure by its SQLState
  class 08, because Spring does not translate a call on the `EntityManager` itself (`applyLocal`). The rollback on the dead connection
  then fails as well, and its exception **replaces** the first one: a Hibernate `TransactionException` over Hikari's "Connection is
  closed", which has no SQLState (`endedOnClosedConnection`). Both also cover a failed commit, which is then repeated: safe, every
  listener is idempotent (`BrokenConnectionIT` freezes the database). What failed first is then only in Spring's log line "Application
  exception overridden by rollback exception". A statement cut this way while it waited for a lock can keep its
  server connection until that lock is released. When you add an
  exception to the not-retryable list or change the connection-failure check, keep the timeout cases of
  `KafkaErrorHandlingConfigTest` and that IT green.
- Products whose rows span several merchants or stores fail the ownership check on every event (DLT): check with
  `SELECT store_product_id FROM inventories GROUP BY 1 HAVING count(DISTINCT merchant_id) > 1 OR count(DISTINCT store_id) > 1`.

## Member access projection (`merchant_member_access`, ADR 0008)

The access checks read it (*Who may do what*), through one query: `MemberAccessPersistenceAdapter.ACTIVE_ROLE`.

- `MerchantMemberChangedConsumer` (group `inventory-merchant-member-changed`, 5 records per poll, 1 thread) →
  `MerchantMemberMapping` (checks JSON types itself, no coercion; the record key must be the member id) →
  `ApplyMemberSnapshotService`: one row per member, written only when the snapshot's **version is higher** and the merchant and
  user are the same. A redelivered, replayed or older snapshot is skipped.
- **Rows are never deleted.** A REMOVED member keeps its row (inactive, no stores), so an old ACTIVE snapshot cannot restore
  access. A REMOVED snapshot is never refused for its `allStores` or `storeIds`.
- Another merchant or user for a stored member (`MemberSnapshotMismatchException`), a record that breaks the contract
  (`InvalidMemberSnapshotException`) and a second member for the same user and merchant (unique constraint) go to
  `MerchantMemberChanged.DLT` at once. That topic is shared with order-service: filter on the header
  `kafka_dlt-original-consumer-group`.
- **A timeout or deadlock on this topic is retried without limit** (`MemberFailureKind.TRANSIENT`, by SQL state), unlike on
  every other topic: a dead-lettered removal would leave the access open. While a record waits, so do this instance's other
  member updates.
- **The projection never logs a member's user id**, nor puts it in the MDC or an exception. (On REST, oms-core's
  `UserIdMdcFilter` puts the caller's own id on the request's log lines, which BR-USR-07 allows.) That is why the consumer replaces a JSON error
  (Jackson quotes the payload) without a cause, the pool sets `logServerErrorDetail=false` (no row values in **any** database
  error of this service; the constraint name stays) and `kafkaProducerListener` does not print a record whose send fails.
  `MemberSnapshotLogLeakTest` guards it, and `MemberProjectionSqlIT` the constraint error. Flyway has its own connection, without that setting: a migration that touches member
  data must not be able to fail with row values.
- `MERCHANT_MEMBERS_ENABLED=false` freezes the copy (a WARN at startup says so). **Never turn it off in a running environment**:
  removed members keep their access and new ones get none.
- Poll sizing: 5 × (20 s pool wait + 5 s transaction + 15 s `socketTimeout`) + 60 s backoff = 260 s < 300 s.

## Health, metrics and alerts

Actuator exposes `health` and `metrics` on port 9058 only (`management.server.port`); every other path there, and all of actuator on
8058, is 401. Exposing another endpoint needs both `application.yaml` and `SecurityConfig`. These two have **no authentication**: keep the port off the public network (the gateway never routes `/actuator`). With the database down, health
answers DOWN after up to 20 s (the pool's connection wait): give a probe a longer timeout and never restart the service on it.

| Metric | Counts | Alert (no backend yet, workspace open question 70) |
|---|---|---|
| `inventory.access.projection.applied`, `…skipped` | snapshots stored; already stored or older | – |
| `inventory.access.projection.failed{kind}` | every failed attempt; `CONNECTION`, `TRANSIENT` or `OTHER` | rising for 5 min: member updates are waiting, a removed member keeps access |
| `inventory.access.projection.dead_lettered` | records sent to `MerchantMemberChanged.DLT` | any: that member's row is out of date until it is published again |
| `inventory.access.denied{reason}` | the access checks: `NOT_FOUND` (not a member, or store not held), `FORBIDDEN` (STAFF adjusting) | a sudden rise |
| `inventory.security.denied{reason}` | the security chains: no token, invalid token, a service not named for the `/internal` path or a path without an entry, signing keys unavailable | any `KEYS_UNAVAILABLE`; a rise of the others |
| `inventory.availability.refused` | 503 `AVAILABILITY_BUSY`: no permit for another cart read | rising: carts show unknown stock; the database is slow, or 4 reads at once are too few |
| `security.jwks.fetch.failures` | gauge: failed fetches of the signing keys in a row | > 0 for 5 min |

`inventory.access.denied` does not count an OWNER naming another merchant's store: the guard passes and the query finds nothing.

Also alert on the lag of group `inventory-merchant-member-changed` (> 60 s).

## Logging (MDC)

- Every log line carries the MDC (`logging.pattern.correlation: "[%X] "`). REST requests get `requestId` (from `X-Request-Id` or
  generated, echoed in the response) and the request values listed in `app.logging.mdc.fields` (oms-core `MdcProperties`;
  defaults: `merchantId`, `storeId`, `productId`, `inventoryId`, `collectionId`, `storeAvailabilityId` as UUID path variables),
  set by oms-core (`RequestIdFilter`, `MdcRequestFieldsInterceptor`). Add a key in `application.yaml`, not in code.
- **Every Kafka listener** opens `KafkaMdc.open(record, mdcPropagation)` first and keeps its whole body inside the scope;
  after decoding it adds `eventId`, `merchantId`, `storeId` and `productId` (catalog events) or `orderId` (stock
  commands; the key is `StockCommandMapping.ORDER_ID`, oms-core `MdcKeys` has none) — always from the payload; the
  header carries correlation keys only. The command consumers call the use case **inside** the scope: the reply's
  `correlation_context` is captured from the MDC of the writing thread. `requestId` comes from the producer's
  `correlationContext` header (oms-core `MdcPropagation.restore`, validated; ADR 0004), so one id covers the whole flow
  from the browser's `X-Request-Id`; without a valid header it is `topic-partition-offset`. Either way it is the same on
  every retry; the DLT recoverer (`KafkaErrorHandlingConfig`) reopens `KafkaMdc` so the DLT line carries it too (not
  the payload ids: for a command the order id is on the consumer's own lines, and in `key=` if the producer keyed by it). The
  error handler's own retry lines have no MDC, except the WARN per failed `MerchantMemberChanged` attempt. Tests use a real `MdcPropagation` (`support/TestMdc`), not a mock.
- SQS listeners open an `MdcScope` with `requestId`/`sqsMessageId`; loops over independent units (e.g. expiry per inventory)
  open a nested scope per unit, with the `catch` **inside** the scope (a try-with-resources `catch` runs after `close()`).
- In application code only `MdcScope` writes the MDC (the oms-core filter/interceptor manage their own keys); the domain never does. A new executor or `@Async`
  needs a `TaskDecorator` that copies the MDC — there is none today.

## Adding a use case — checklist

1. **Domain**: rule in the aggregate method; throw a domain exception.
2. **Port + command**: `application/usecase/<area>/XxxUseCase`, `application/command/XxxCmd` (carry `MerchantId`, `StoreId` and, for a seller endpoint, `UserId actor`).
3. **Service**: `application/service/XxxService` with `@UseCase` + `@Transactional`. **A seller use case calls `StockAccessGuard` before it reads or writes any data** (only setting timeouts may come first), and its queries filter by merchant and store. Stock changes through a guarded repository method (see invariants).
4. **Audit**: write a `StockMovement` with the right `StockMovementType`, `reference_type` and `reference_id` for every quantity change, the actor if a member made it and the client's key if it sends one.
5. **Entry point**: REST controller (under `…/merchants/{merchantId}/stores/{storeId}`, `@CurrentUser UserId actor`) or a consumer in `infrastructure/message`. Consumers map the external DTO to a command and must be **idempotent** (Kafka delivery is at-least-once).
6. **Errors**: map in `InventoryExceptionHandler` (extends `oms-core` `GlobalExceptionHandler`).
7. **Migration**: `src/main/resources/db/migration/V<next>__<what>.sql` (latest is `V9`); every table has `merchant_id`.
   Exception: `inventory.debezium_heartbeat` belongs to the connector setup (`development` repo SQL script) and has no
   `merchant_id`. It is not managed by Flyway today: do not add a migration for it while the `development` script creates
   it (moving it is open question 55 in oms-workspace). Events go through `outbox_events`; a new table that must reach
   Kafka needs a change to the connector setup in `development`.
8. **Tests** mirroring the package: domain, service, adapter, controller/consumer. A new endpoint also goes into `EndpointAccessMatrixTest` (it fails until the endpoint has a decided access) and, for a seller endpoint, `StockAccessIT`.

## Tests

- **Unit tests** (`src/test`): JUnit 5 + Mockito, no DB, most without a Spring context. `EndpointAccessMatrixTest` is a `@WebMvcTest`
  slice with the real `SecurityConfig` and mocked use cases (`jwt()` bypasses the decoder: issuer, audience and expiry are oms-core's
  tests); `SecurityConfigPropertiesTest` pins the committed `oms.security` and client lists, `SecurityConfigStartupTest` which lists stop a
  start, `InternalAccessSliceTest` who may call which `/internal` path, `ConnectionBudgetCheckTest` the pool against what uses it. Run: `./gradlew test`.
- **No test may start `InventoryApplication`**: its Kafka and SQS listeners default to localhost and fixed group names, so the test
  would take the local stack's records and commit their offsets.
- **Integration tests** (`src/integrationTest`, Gradle suite `integrationTest`, Docker needed): Testcontainers
  `postgres:16-alpine`, Flyway V1..Vn, the JPA slice with the persistence adapters and the stock command services
  (`support/PostgresIT`; no Kafka/SQS). They cover the native SQL, constraints, JSONB, `FOR UPDATE`, lock timeouts and
  races, transaction timeouts, and the outbox as Debezium would see it in the WAL (a `test_decoding` slot, `support/WalSlot`; the container runs with `wal_level=logical`) (`StockSqlIT`, `StockCommandsIT`, `StockConcurrencyIT`, `StockCommandTransactionIT`, `OutboxSqlIT`, `StockRepliesIT`, `OutboxFailureIT`), the command consumers on the real use cases (`StockCommandConsumersIT`: JSON record in, rows and the reply in the WAL out), the real timeout exceptions against the Kafka error handler (`StockCommandErrorClassificationIT`), the membership projection (`MemberProjectionSqlIT`, `MerchantMemberChangedConsumerIT`), who may read and adjust stock (`StockAccessIT`: each role on each use case, paging, query plans, a held member row), an adjust once per key (`StockAdjustIdempotencyIT`: repeats, refusals, forced overlaps, a held key or row) and the two ports (`ManagementPortIT`: a small web context on random ports, no database). Not covered by any automated test (no broker): that the listener container applies the `@KafkaListener` settings and the error handler bean, the deserializers, DLT publishing and topic creation — check by hand with `kafka-console-producer` after a change there, on a **separate** Kafka, Postgres and LocalStack: the consumer groups are literals, so a second instance on the shared local stack would take records from the running service and commit its offsets. Override the bootstrap servers, `SPRING_DATASOURCE_URL` **and** `SPRING_FLYWAY_URL`, `AWS_ENDPOINT` **and** `SPRING_CLOUD_AWS_ENDPOINT`, and both ports. Run: `./gradlew integrationTest`; CI job `Integration tests`
  (not a required check yet). Any change to native SQL or locking needs an IT here.
  `AvailabilityIT`: exact rows, the cut number, one statement (`pg_stat_statements`), the plan, no waiting in either direction, the
  deadline, 20 reads at once. `BrokenConnectionIT`: a database that stops answering (`PostgresIT.whileFrozen`).

## Git workflow

Branch **from `develop`** and open PRs **into `develop`** (`feature/...`, `fix/...`, `docs/...`).
`master` only receives `develop` through release PRs — never target `master` directly.

## Build & run

oms-core: locally `../oms-core` next to this repo is used as a composite build (`oms-workspace/scripts/sync-repos.sh`);
CI and releases use the pinned `coreVersion` (`gradle.properties`) from GitHub Packages (ADR 0005). To take an oms-core
change: merge it into oms-core `master` with its `version` bumped (published automatically), then bump `coreVersion` in a PR. Without `../oms-core` a local build needs
`gpr.user`/`gpr.key` (classic token, `read:packages`) in `~/.gradle/gradle.properties`. Never merge an `-rc` pin (`core-pin` check).
Infra from the `development` repo (Postgres, Kafka, LocalStack with SQS queue + EventBridge rule via Terraform).
`./gradlew bootRun --args='--spring.profiles.active=localdev'` → Swagger at `http://localhost:8058/swagger-ui.html`,
health at `http://localhost:9058/actuator/health`. The profile points at the local Keycloak (port 8180) and opens the API docs; anywhere
else `OMS_SECURITY_ISSUER_URI` and `OMS_SECURITY_JWK_SET_URI` are required.
In Docker: `Dockerfile` copies the jar that `./gradlew bootJar` built; `development`'s `docker/apps.sh up` builds and starts it with the other services
(its `docs/local-apps.md`). A setting with a `localhost` default needs its container address in that repo's `docker-compose.apps.yml`.
Profile `core` is always included (`spring.profiles.include` in `application.yaml`): the springdoc and AWS client settings
(`aws.region`, `endpoint`, `access-key`, `secret-key`) come from oms-core's `application-core.yaml`, so the OpenAPI JSON is at
`/api-docs`. A profile file wins over `application.yaml`: override those values with an environment variable or in
`application-localdev.yaml`, not in `application.yaml` (`CoreProfileConfigTest`).

## Known gaps (do not assume these work)

- Kafka DLT topics (`ProductCreated.DLT`, `ProductUpdated.DLT`, `ReserveStock.DLT`, `ConfirmStockReservation.DLT`, `ReleaseStockReservation.DLT`, `MerchantMemberChanged.DLT`) have no alerting and no replay tool; records there are only visible as an ERROR log, and for `MerchantMemberChanged.DLT` also in the metric `dead_lettered` (oms-workspace open question 17). **A stock command in a DLT gets no reply**: order-service's saga notices by its timeout (a reserve) or keeps re-sending (a confirm or release, with an alert from attempt 3; ADR 0006, 0007). SQS `reservation-expire` has no DLQ.
- The command topics' producer is order-service (`PlaceCheckout` still off until its go-live gates): no end-to-end test runs both services yet; the consumers are tested with unit and integration tests and with messages sent by hand. order-service deduplicates the replies by its order state, not by `causationId` (ADR 0006 obligation 4, amended 2026-11-22), so a re-published reply needs nothing special here. Locally Kafka has no ACLs; in production only order-service may write the command topics (ADR 0006).
- The internal `POST /internal/v1/inventory/inventories` (`CreateInventoryService`, kept for support, no caller today; needs an `ops` service token: `development` `docs/local-data.md`, *a service token*) bypasses the catalog version gate and creates **INACTIVE** rows (not orderable, BR-INV-08). Such a row becomes orderable only through a later `ProductUpdated` of that product, and only if the request's `productId` owns the SKU in the catalog (otherwise the sync skips it as claimed by another product and it stays INACTIVE); `ProductCreated` (also from a DLT replay) never changes an existing row, so support makes it sellable by changing the product in stores-service. A row in another merchant or store makes every later event of that product go to the DLT. It inserts in request order (not sorted by SKU), so it can deadlock with the sync; Postgres aborts one side and the sync is retried. Stock can still be adjusted on an INACTIVE row (BR-INV-10).
- **`OMS_SECURITY_INTERNALMODE=OPEN` is an emergency switch with limits**: calls to `/internal` without a token pass again (a
  WARN at startup), but a token that is sent is still checked. It helps with a wrong client list (even one that would stop a normal start); not with a wrong issuer
  or audience, nor with keys that cannot be loaded.
- Replies are published only while the connector's slot exists: rows written before the slot was created, or while it was lost, are never published (the outbox is always empty, nothing to re-read).
- Order headers (`stock_reservation_orders`) are never cleaned up (one row per order).
- The storefront read by product takes no merchant and returns exact quantities and `merchantId` to anyone (workspace open question 34).
- `ProductCreatedEvent` and `ProductUpdatedEvent` DTOs duplicate the producer's classes in stores-service — keep both in sync with `oms-workspace/architecture/contracts/events/*.schema.json`.
