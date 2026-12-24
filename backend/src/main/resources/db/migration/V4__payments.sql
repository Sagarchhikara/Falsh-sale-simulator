CREATE TABLE payments (
  id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  order_id     uuid NOT NULL REFERENCES orders,
  status       text NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'REFUND_DUE', 'REFUNDED')),
  amount_paise bigint NOT NULL,
  gateway_ref  text NOT NULL UNIQUE,
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now()
);

-- One payment in progress per order
CREATE UNIQUE INDEX one_pending_payment
  ON payments (order_id)
  WHERE status = 'PENDING';

-- The latest payment of an order
CREATE INDEX payments_of_an_order ON payments (order_id, created_at DESC);

-- Lets the refund job find its work quickly
CREATE INDEX refunds_due ON payments (created_at) WHERE status = 'REFUND_DUE';
