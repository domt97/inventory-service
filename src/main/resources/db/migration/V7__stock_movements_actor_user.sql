-- The staff member behind a stock movement (BR-USR-07, ADR 0008): the IdP subject, never an email or name. NULL for a
-- movement made by a stock command or the expiry sweep, and for every row written before identity existed. Nothing
-- writes it yet (expand step): the inserts name their columns, so instances that do not know it keep working.

-- Fail fast instead of queueing behind running transactions and blocking every query on stock_movements.
SET LOCAL lock_timeout = '5s';

-- Nullable and without a default: no table rewrite.
ALTER TABLE stock_movements
    ADD COLUMN actor_user_id VARCHAR(255) NULL;
