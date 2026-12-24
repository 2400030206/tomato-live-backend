ALTER TABLE orders ADD COLUMN delivery_latitude DOUBLE PRECISION;
ALTER TABLE orders ADD COLUMN delivery_longitude DOUBLE PRECISION;
ALTER TABLE orders ADD COLUMN expected_delivery_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE orders ADD COLUMN unmatched_since TIMESTAMP WITH TIME ZONE;
ALTER TABLE orders ADD CONSTRAINT delivery_point CHECK (
    (delivery_latitude IS NULL AND delivery_longitude IS NULL) OR
    (delivery_latitude IS NOT NULL AND delivery_longitude IS NOT NULL
        AND delivery_latitude BETWEEN -90 AND 90 AND delivery_longitude BETWEEN -180 AND 180)
);
-- Historical identifier from another accepted offer under the rider lock. A cross-order
-- foreign-key check here would lock a second order after the rider and invert lock order.
ALTER TABLE delivery_offers ADD COLUMN batch_partner_order_id UUID;
ALTER TABLE delivery_offers ADD CONSTRAINT distinct_batch_orders CHECK (batch_partner_order_id <> order_id);
ALTER TABLE delivery_offers ADD COLUMN withdrawn_acceptance_at TIMESTAMP WITH TIME ZONE;
CREATE INDEX orders_by_status ON orders (status, restaurant_id);
CREATE INDEX active_route_orders ON delivery_offers (rider_id, state, order_id);
CREATE INDEX events_by_state_and_time ON order_status_history (status, changed_at, order_id);
CREATE INDEX recent_acceptances ON delivery_offers (accepted_at);
