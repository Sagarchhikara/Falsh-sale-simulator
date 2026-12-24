CREATE TABLE races (
  id         uuid PRIMARY KEY,
  buyers     integer NOT NULL,
  units      integer NOT NULL,
  result     jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX latest_race ON races (created_at DESC);

-- The prepared race buyers. No password matches the hash "!", so nobody can log in as one.
INSERT INTO users (email, password_hash, role)
SELECT 'race-' || n || '@race.invalid', '!', 'BUYER' FROM generate_series(1, 100) n;
