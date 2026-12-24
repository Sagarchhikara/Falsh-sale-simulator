-- A race is saved without a result while it runs, and this index allows only one such row.
ALTER TABLE races ALTER COLUMN result DROP NOT NULL;

CREATE UNIQUE INDEX one_running_race
  ON races ((result IS NULL))
  WHERE result IS NULL;
