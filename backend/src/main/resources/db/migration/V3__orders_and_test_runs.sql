CREATE TABLE orders (
  id          uuid PRIMARY KEY,
  sale_id     uuid NOT NULL REFERENCES sales,
  user_id     uuid NOT NULL REFERENCES users,
  status      text NOT NULL CHECK (status IN ('RESERVED', 'PAID', 'EXPIRED', 'CANCELLED')),
  price_paise bigint NOT NULL,
  expires_at  timestamptz NOT NULL,
  paid_at     timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);

-- One active order per buyer per sale
CREATE UNIQUE INDEX one_active_order
  ON orders (sale_id, user_id)
  WHERE status IN ('RESERVED', 'PAID');

-- Lets the expiry job find overdue holds quickly
CREATE INDEX overdue_holds
  ON orders (expires_at)
  WHERE status = 'RESERVED';

-- "My orders", newest first
CREATE INDEX orders_of_a_buyer ON orders (user_id, created_at DESC);

CREATE TABLE idempotency_keys (
  user_id    uuid NOT NULL REFERENCES users,
  key        uuid NOT NULL,
  sale_id    uuid NOT NULL REFERENCES sales,
  -- Checked at commit, because the key is inserted before its order
  order_id   uuid NOT NULL REFERENCES orders DEFERRABLE INITIALLY DEFERRED,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, key)
);

CREATE TABLE test_runs (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  sale_id     uuid NOT NULL REFERENCES sales,
  strategy    text NOT NULL,
  config      jsonb NOT NULL,
  summary     jsonb,
  samples     jsonb,
  oversold_by integer,
  started_at  timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz
);

-- Race and load-test sales need a product too. This one is hidden from the admin's product list.
INSERT INTO products (id, name, description, image_url, price_paise)
VALUES ('00000000-0000-0000-0000-000000000001', 'Test unit', 'Used by races and load tests', '/test.webp', 100);
