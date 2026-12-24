-- The movement page reads one inventory's rows newest first, by (created_at, id). Not by id: stock_movements_seq hands out
-- ids in blocks of 20 per connection, so they do not follow time.
-- Fail fast instead of queueing behind running transactions and blocking every query on stock_movements.
SET LOCAL lock_timeout = '5s';

-- A plain CREATE INDEX makes writes to stock_movements wait while it builds. Fine here: no shared environment holds data yet
-- (ADR 0003). A later index on a large table needs CREATE INDEX CONCURRENTLY, outside a transaction.
CREATE INDEX idx_stock_movement_inventory_created ON stock_movements (inventory_id, created_at, id);

-- Covered by the first column of the new index.
DROP INDEX idx_stock_movement_inventory;
