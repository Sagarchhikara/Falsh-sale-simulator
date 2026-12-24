CREATE TABLE users (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  email         text NOT NULL UNIQUE,
  password_hash text NOT NULL,
  role          text NOT NULL CHECK (role IN ('BUYER', 'ADMIN')),
  created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE products (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name        text NOT NULL,
  description text NOT NULL,
  image_url   text NOT NULL,
  price_paise bigint NOT NULL CHECK (price_paise > 0),
  created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sales (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  product_id      uuid NOT NULL REFERENCES products,
  total_stock     integer NOT NULL,
  available_stock integer NOT NULL,
  starts_at       timestamptz NOT NULL,
  ends_at         timestamptz NOT NULL,
  hold_seconds    integer NOT NULL CHECK (hold_seconds > 0),
  status          text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'PAUSED', 'ENDED')),
  strategy        text NOT NULL CHECK (strategy IN ('NAIVE', 'ROW_LOCK', 'ATOMIC')),
  purpose         text NOT NULL CHECK (purpose IN ('SHOP', 'RACE', 'LOADTEST')),
  created_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT stock_in_range CHECK (available_stock BETWEEN 0 AND total_stock),
  CONSTRAINT ends_after_start CHECK (ends_at > starts_at),
  CONSTRAINT shop_is_never_naive CHECK (purpose <> 'SHOP' OR strategy <> 'NAIVE')
);
