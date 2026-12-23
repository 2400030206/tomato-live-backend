-- Bring existing fixed-width columns and fresh installations to the same schema.
-- Every SHA-256 fingerprint must have 64 characters, without space padding.
ALTER TABLE orders ALTER COLUMN request_fingerprint SET DATA TYPE VARCHAR(64);
ALTER TABLE orders ADD CONSTRAINT order_fingerprint_length
    CHECK (CHAR_LENGTH(request_fingerprint) = 64);
