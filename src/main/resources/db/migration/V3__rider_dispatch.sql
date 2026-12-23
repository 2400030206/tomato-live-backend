ALTER TABLE user_accounts ADD COLUMN pickup_latitude DOUBLE PRECISION;
ALTER TABLE user_accounts ADD COLUMN pickup_longitude DOUBLE PRECISION;
ALTER TABLE user_accounts ADD CONSTRAINT restaurant_pickup CHECK (
    (pickup_latitude IS NULL AND pickup_longitude IS NULL) OR
    (role = 'RESTAURANT' AND pickup_latitude IS NOT NULL AND pickup_longitude IS NOT NULL
        AND pickup_latitude BETWEEN -90 AND 90 AND pickup_longitude BETWEEN -180 AND 180)
);

ALTER TABLE rider_profiles ADD COLUMN last_seen_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE rider_profiles ADD COLUMN occupied INTEGER NOT NULL DEFAULT 0;
ALTER TABLE rider_profiles ADD CONSTRAINT within_capacity CHECK (occupied BETWEEN 0 AND capacity);
-- Pre-migration coordinates have no reliable freshness timestamp.
UPDATE rider_profiles SET online = FALSE, latitude = NULL, longitude = NULL
WHERE last_seen_at IS NULL AND (online OR latitude IS NOT NULL OR longitude IS NOT NULL);
ALTER TABLE rider_profiles ADD CONSTRAINT online_has_heartbeat CHECK (NOT online OR last_seen_at IS NOT NULL);
CREATE INDEX rider_freshness ON rider_profiles (online, last_seen_at);

-- One outstanding work item per order. Every retry cycle gets a distinct message ID.
CREATE TABLE dispatch_outbox (
    event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES orders(id) ON DELETE CASCADE,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP WITH TIME ZONE,
    attempts INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX outbox_due ON dispatch_outbox (available_at, event_id);
INSERT INTO dispatch_outbox (order_id) SELECT id FROM orders WHERE status = 'READY';

-- Acceptance turns the reservation itself into the assignment.
CREATE TABLE delivery_offers (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id UUID NOT NULL REFERENCES rider_profiles(id),
    state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'WITHDRAWN', 'DELIVERED')),
    offered_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    accepted_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT offer_window CHECK (expires_at = offered_at + INTERVAL '30' SECOND),
    CONSTRAINT timely_acceptance CHECK (
        (state IN ('ACCEPTED','DELIVERED') AND accepted_at IS NOT NULL
            AND accepted_at >= offered_at AND accepted_at < expires_at)
        OR (state IN ('PENDING','EXPIRED','WITHDRAWN') AND accepted_at IS NULL)
    ),
    UNIQUE (order_id, rider_id)
);
CREATE INDEX offers_due ON delivery_offers (state, expires_at);
CREATE INDEX rider_offers ON delivery_offers (rider_id, state, expires_at);
