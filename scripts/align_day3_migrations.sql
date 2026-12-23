-- One-time PostgreSQL upgrade for databases that already ran the original
-- V2 or V3. Back up the database and stop the old app before running this.
-- The type is unchanged (CHAR = CHARACTER). V3's new predicate only skips
-- rows that already have the desired values when last_seen_at is introduced.
-- Never realign an unrecognized migration or rerun the rider cleanup.
BEGIN;
LOCK TABLE flyway_schema_history IN EXCLUSIVE MODE;

UPDATE flyway_schema_history
SET checksum = 1311608011
WHERE version = '2' AND script = 'V2__orders_and_payments.sql'
  AND type = 'SQL' AND success AND checksum = -1875886832;

UPDATE flyway_schema_history
SET checksum = 66202795
WHERE version = '3' AND script = 'V3__rider_dispatch.sql'
  AND type = 'SQL' AND success AND checksum = 1743761923;

COMMIT;
