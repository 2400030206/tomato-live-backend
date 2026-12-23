-- One-time PostgreSQL upgrade for databases that already ran the original
-- V2 or V3. Back up the database and stop the old app before running this.
-- V5 converts both original fixed-width types and enforces length for all installs.
-- V3's new predicate only skips rows already in the desired state.
-- Never realign an unrecognized migration or rerun the rider cleanup.
BEGIN;
LOCK TABLE flyway_schema_history IN EXCLUSIVE MODE;

UPDATE flyway_schema_history
SET checksum = 1845162955
WHERE version = '2' AND script = 'V2__orders_and_payments.sql'
  AND type = 'SQL' AND success AND checksum IN (-1875886832, 1311608011);

UPDATE flyway_schema_history
SET checksum = 66202795
WHERE version = '3' AND script = 'V3__rider_dispatch.sql'
  AND type = 'SQL' AND success AND checksum = 1743761923;

COMMIT;
