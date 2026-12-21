CREATE TABLE user_accounts (
    id UUID PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    email VARCHAR(254) UNIQUE,
    password_hash VARCHAR(60),
    role VARCHAR(16) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT normalized_email CHECK (email = LOWER(TRIM(email))),
    CONSTRAINT account_credentials CHECK (
        (email IS NOT NULL AND password_hash IS NOT NULL)
        OR (email IS NULL AND password_hash IS NULL AND role <> 'ADMIN')
    )
);

CREATE TABLE rider_profiles (
    id UUID PRIMARY KEY REFERENCES user_accounts(id) ON DELETE CASCADE,
    capacity INTEGER NOT NULL CHECK (capacity > 0),
    latitude DOUBLE PRECISION CHECK (latitude BETWEEN -90 AND 90),
    longitude DOUBLE PRECISION CHECK (longitude BETWEEN -180 AND 180),
    online BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT rider_coordinates CHECK (
        (latitude IS NOT NULL AND longitude IS NOT NULL)
        OR (latitude IS NULL AND longitude IS NULL AND NOT online)
    )
);
