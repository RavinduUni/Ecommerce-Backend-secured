-- Hibernate may have created status as an ENUM without CANCELLED. Plain text accepts every status.
ALTER TABLE order_entity MODIFY COLUMN status VARCHAR(20);

-- The Stripe Checkout page that belongs to each order.
ALTER TABLE order_entity ADD COLUMN stripe_session_id VARCHAR(255);
ALTER TABLE order_entity ADD CONSTRAINT uk_order_stripe_session UNIQUE (stripe_session_id);