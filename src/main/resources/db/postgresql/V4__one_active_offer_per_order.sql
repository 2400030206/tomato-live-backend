CREATE UNIQUE INDEX one_active_offer_per_order ON delivery_offers (order_id)
    WHERE state IN ('PENDING', 'ACCEPTED');
