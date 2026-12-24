ALTER TABLE sales DROP CONSTRAINT sales_strategy_check;
ALTER TABLE sales ADD CONSTRAINT sales_strategy_check
  CHECK (strategy IN ('NAIVE', 'ROW_LOCK', 'ATOMIC', 'REDIS', 'QUEUE'));
