CREATE TABLE orders (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL REFERENCES user_accounts(id),
    restaurant_id UUID NOT NULL REFERENCES user_accounts(id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_fingerprint CHARACTER(64) NOT NULL,
    total NUMERIC(14, 2) NOT NULL CHECK (total > 0),
    delivery_address VARCHAR(500),
    status VARCHAR(16) NOT NULL CHECK (status IN
        ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    UNIQUE (customer_id, idempotency_key)
);

CREATE TABLE order_items (
    order_id UUID NOT NULL REFERENCES orders(id),
    line_no INTEGER NOT NULL,
    name VARCHAR(120) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(14, 2) NOT NULL CHECK (unit_price > 0),
    PRIMARY KEY (order_id, line_no)
);

CREATE TABLE order_status_history (
    sequence_no BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    status VARCHAR(16) NOT NULL CHECK (status IN
        ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    changed_by UUID NOT NULL REFERENCES user_accounts(id),
    changed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (order_id, status)
);

-- Only verified success events are stored. One event can pay exactly one order.
CREATE TABLE payment_events (
    event_id VARCHAR(128) PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES orders(id),
    amount NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    signed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
