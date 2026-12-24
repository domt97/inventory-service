-- A manual adjustment counts once per key (BR-INV-12): the client's Idempotency-Key is stored on the movement it made. NULL for
-- order movements, for the old adjust path and for every row written before. Kept as long as the movement, so there is
-- nothing to expire or clean up.
-- Fail fast instead of queueing behind running transactions and blocking every query on stock_movements.
SET LOCAL lock_timeout = '5s';

-- Expand only: the other inserts name their columns, so instances that do not know it keep working. The ALTER's exclusive lock is
-- held until the index below is built, so reads of stock_movements wait too. Fine here: no shared environment holds data yet
-- (ADR 0003). On a large table: the column alone, then CREATE INDEX CONCURRENTLY in a migration of its own.
ALTER TABLE stock_movements
    ADD COLUMN idempotency_key UUID NULL;

-- Per inventory, so a key never says anything about another store. A concurrent insert of the same key waits here for the first.
CREATE UNIQUE INDEX uk_stock_movement_idempotency_key
    ON stock_movements (inventory_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
