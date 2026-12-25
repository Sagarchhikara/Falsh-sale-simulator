# Flash-sale service: full project spec

Dec 23, 2026 · @Sagar Chhikara

## Summary

This service sells a small amount of stock to a very large crowd and never sells a unit twice. The main demo sends 10,000 purchase attempts at 100 units, first with a deliberately broken version and then with fixed ones.

### What success looks like

| Goal | Measured by | Target |
| --- | --- | --- |
| No overselling | Held and paid orders beyond total stock | 0 in every fixed strategy |
| No lost stock | Available + held + paid = total stock | True after every test |
| No duplicate orders | Orders created by one request sent 5 times | 1 |
| Known speed | p50, p95 and p99 latency per strategy | Measured and published, no target set in advance |

### Decisions

| Topic | Decision |
| --- | --- |
| Who builds it | Mostly a coding agent, one phase at a time, with Sagar reviewing each phase |
| Screens | Public race demo, buyer sale page, admin panel, live load-test dashboard |
| Payments | Simulated gateway that can succeed, fail, run slow or send a callback twice |
| Login | Email and password, JWT, two roles: buyer and admin |
| Purchase limit | 1 unit per buyer per sale |
| Hold time | 5 minutes by default, set per sale |

### Scope

**Version 1** covers login, sales, reservations, payment, expiry, all four screens, and three strategies: naive, row lock and atomic update.

**Version 2** adds Redis and a queue as two more strategies to compare.

**Not included:** a cart, multiple units per order, delivery, real money, email sending, coupons and product search.

## Architecture

One Spring Boot application talks to one PostgreSQL database, and the database is the only source of truth for stock. Redis joins in version 2 as a fast gate in front of it, never as a replacement.

*Diagram: PostgreSQL decides who gets a unit; everything else asks it (system overview · solid = version 1, dashed = version 2)*

React app in the browser · Race demo · Sale page · Admin panel · Dashboard\
k6 load test · 10,000 purchase attempts · Started from the terminal\
JSON over HTTP\
Spring Boot application\
Login and sales · Tokens, roles, products · Draft, publish, pause, end\
Reservation · Checks the retry key · Runs the chosen strategy\
Orders and payments · Holds, receipts, cancel · Handles signed callbacks\
Expiry job · Runs every second · Returns unpaid units\
Fake payment gateway · Success, fail, slow, twice · Calls back like a real one\
Live metrics · Requests, latency, stock · Feeds the load dashboard\
Short SQL transactions\
PostgreSQL · Sales, orders, payments, retry keys · The only source of truth for stock\
Redis (version 2) · Turns away sold-out buyers · Holds the request queue

### Tech stack

| Layer | Choice | Why |
| --- | --- | --- |
| Backend | Java 21, Spring Boot 4.2.x, Maven | [4.2.1 is the version shown on the Spring site](https://spring.io/projects/spring-boot) |
| Database access | `JdbcClient` with hand-written SQL, no JPA | Locks and conditional updates stay visible in the code |
| Database | PostgreSQL, Flyway for migrations | Row locks, partial unique indexes, `SKIP LOCKED` |
| Frontend | React, Vite, TypeScript, Tailwind | Same family as SkillSync |
| Frontend data | TanStack Query, React Router, Recharts | Polling, routing and charts |
| Load testing | k6 | Scripted load with latency percentiles |
| Tests | JUnit, Testcontainers | Concurrency tests need a real PostgreSQL |
| Local setup | Docker Compose | One command starts everything |
| Version 2 | Redis | Stock gate and stream-based queue |

Many online tutorials still use Spring Boot 3. The coding agent must check the 4.2 documentation for dependency names and configuration.

## Features

Eleven features make up the product; F1 to F9 and F11 are version 1, and F10 is version 2. A feature is finished only when every “Done when” line is covered by an automated test or a recorded manual check.

### F1. Accounts and login

- A buyer registers with an email and a password of at least 8 characters.
- Emails are trimmed and lowercased before saving. Passwords are stored as BCrypt hashes.
- Login returns a JWT that lasts 2 hours and carries the user ID and role.
- Registration always creates a buyer. The one admin account comes from environment variables at startup.

**Done when**

- A wrong password and an unknown email return the same error.
- A buyer calling any admin endpoint gets 403.

### F2. Products and sales (admin)

- A product has a name, description, image URL and price.
- A sale links to one product and sets the stock, start time, end time, hold time and strategy. The hold is 60 to 900 seconds; the loadtest profile also allows 5.
- A sale is created as a draft and can be edited only while it is a draft.
- The admin can publish, pause, resume and end a sale. An ended sale can’t be reopened.
- Pausing or ending stops new reservations. Buyers who already hold a unit can still pay until their timer ends.

**Done when**

- Publishing fails if stock is below 1 or the end time isn’t after the start time.
- Stock can’t be edited after publishing.

### F3. Sale page (buyer)

- Shows the product, price, countdown, remaining stock and one Buy button.
- The countdown follows server time, so a wrong clock on the buyer’s device changes nothing.
- Remaining stock refreshes every 2 seconds and may be slightly old. The reservation step alone decides who gets a unit.

**Done when**

- The button becomes active at the start time without a page reload.
- A request sent before the start time is refused by the server, even if the button is bypassed.

### F4. Reserve a unit

- Pressing Buy holds one unit for that buyer and starts the hold timer.
- The stock change and the order are saved in the same transaction, so both happen or neither does.
- A buyer can have only one held or paid order per sale. After an expiry or cancellation they may try again.

**Done when**

- 1,000 parallel requests for 100 units create exactly 100 orders in both fixed strategies.
- Two parallel requests from one buyer, with different request IDs, create one order.

### F5. Safe retries

- Each press of Buy carries a unique `Idempotency-Key`. Retrying the same press reuses the same key.
- If that key already succeeded, the server returns the original order.
- Failed attempts aren’t stored, so a retry after a failure is checked again from the start.

**Done when**

- The same request sent 5 times in parallel creates one order, and all 5 responses show the same order ID.
- Reusing a key for a different sale is refused.

### F6. Simulated payment

- The buyer pays for a held order through a fake gateway that sits behind a `PaymentGateway` interface.
- The gateway answers later with a signed callback, as a real one would.
- The checkout offers four test outcomes: success, failure, slow success and duplicate callback.
- A failed payment keeps the hold, so the buyer can try again until the timer ends.

**Done when**

- A duplicate callback changes nothing the second time.
- A callback with a wrong signature is rejected.
- A payment that succeeds after the hold ended is refunded, and the order stays expired.

### F7. Expiry and cancellation

- A background job runs every second, expires overdue holds and returns their units to the sale.
- A buyer can cancel a held order, which returns the unit at once.
- Paid orders can’t be cancelled.

**Done when**

- When payment and expiry happen together, exactly one of them wins.
- Each expired or cancelled order returns its unit exactly once.

### F8. My orders

- Lists the buyer’s orders, newest first, with status, price and time left on any hold.
- A buyer can see only their own orders.

**Done when**

- Opening someone else’s order returns 404, so the page doesn’t reveal that it exists.

### F9. Load-test dashboard (admin)

- Shows a live view of requests per second, successful reservations, sold-out replies, errors, latency and remaining stock.
- Shows a large “Oversold by” number: green at 0, red above 0.
- Saves each run and compares strategies side by side.
- Tests are started from the terminal. The dashboard only watches and records them.

**Done when**

- A naive run shows overselling and an atomic run shows 0, both without a page reload.

### F10. Redis and queue strategies (version 2)

- **Redis gate:** rejects sold-out buyers before they reach the database.
- **Queue:** accepts the request at once, processes requests in order, and lets the buyer’s page check for the result. The worker saves up to one batch of orders in a single transaction.

**Done when**

- Stopping Redis during a test never causes overselling.
- Both strategies pass every F4, F5 and F7 check.
- A request in a batch gets the same answer as it would alone, and one that fails changes nothing for the others.

### F11. Race demo (public, version 1)

- Any visitor can press one button and watch 100 virtual buyers compete for 10 units, with no login.
- The server runs the race twice with the same buyers in the same order: once with NAIVE and once with ATOMIC.
- Every result comes from the real reservation code and PostgreSQL. The page never makes up or adjusts a number.
- Each unit has its own shelf on screen. Buyers who were sold the same unit pile up on the same shelf.
- Clicking a crowded shelf shows which buyers read the same stock number and why each was sold the unit.
- A race takes well under the time a person can follow, so the page replays it slowly and says so.
- Each race has its own link that replays the same result.

**Done when**

- The fixed side shows 10 orders on 10 different shelves in 50 races in a row.
- The totals on screen match the orders saved in the database for that race.
- If the broken side happens not to oversell, the page says so and offers another run.
- Starting a race while another is running shows the latest saved race, not an error page.
- Race buyers and sales never appear in the shop or in normal admin lists.

## Data model

Eight tables hold everything, and the database itself enforces the most important rules. Money is stored in paise as whole numbers, and times are stored as `timestamptz`. IDs are UUIDs unless the table says otherwise.

| Table | Main columns | Rules enforced by the database |
| --- | --- | --- |
| `users` | id, email, password\_hash, role, created\_at | Email is unique |
| `products` | id, name, description, image\_url, price\_paise, created\_at | Price is above 0 |
| `sales` | id, product\_id, total\_stock, available\_stock, starts\_at, ends\_at, hold\_seconds, status, strategy, purpose, created\_at | Available stock is between 0 and total stock; end is after start; a SHOP sale can’t use NAIVE |
| `orders` | id, sale\_id, user\_id, status, price\_paise, expires\_at, paid\_at, created\_at | One held or paid order per buyer per sale |
| `payments` | id, order\_id, status, amount\_paise, gateway\_ref, created\_at, updated\_at | One pending payment per order; gateway\_ref is unique |
| `idempotency_keys` | user\_id, key, sale\_id, order\_id, created\_at | Primary key is (user\_id, key) |
| `test_runs` | id, sale\_id, strategy, config (jsonb), summary (jsonb), samples (jsonb), oversold\_by, started\_at, finished\_at | None |
| races | id, buyers, units, result (jsonb), created\_at | None |

### Status values

| Field | Values |
| --- | --- |
| Sale status | DRAFT, PUBLISHED, PAUSED, ENDED |
| Order status | RESERVED, PAID, EXPIRED, CANCELLED |
| Payment status | PENDING, SUCCEEDED, FAILED, REFUND\_DUE, REFUNDED |
| Strategy | NAIVE, ROW\_LOCK, ATOMIC; later REDIS, QUEUE |
| Sale purpose | SHOP, RACE, LOADTEST |

A sale is open when it is PUBLISHED and the server time is between its start and end. “Open” is calculated on each request and never stored.

*Diagram: An order leaves RESERVED exactly once, by one of three routes (order states · 1 start, 3 endings)*

Buy pressed\
RESERVED · One unit held · Timer is running\
PAID · Payment arrived in time · Unit stays sold\
EXPIRED · Timer ran out first · Unit goes back on sale\
CANCELLED · Buyer gave up the hold · Unit goes back on sale

PAID, EXPIRED and CANCELLED are final. A payment that succeeds after EXPIRED or CANCELLED is refunded and never reopens the order.

### Key indexes

```sql
-- One active order per buyer per sale
CREATE UNIQUE INDEX one_active_order
  ON orders (sale_id, user_id)
  WHERE status IN ('RESERVED', 'PAID');

-- Lets the expiry job find overdue holds quickly
CREATE INDEX overdue_holds
  ON orders (expires_at)
  WHERE status = 'RESERVED';

-- One payment in progress per order
CREATE UNIQUE INDEX one_pending_payment
  ON payments (order_id)
  WHERE status = 'PENDING';
```

### The stock rule

This must hold for every sale after every test, except under the naive strategy:

```sql
SELECT s.id, s.total_stock, s.available_stock,
       count(o.id) AS active_orders,
       s.total_stock - s.available_stock - count(o.id) AS difference
FROM sales s
LEFT JOIN orders o
  ON o.sale_id = s.id AND o.status IN ('RESERVED', 'PAID')
GROUP BY s.id;
```

A difference of 0 is correct. Below 0 means more orders than units taken from stock, which is overselling in progress. Above 0 means units have gone missing.

## Stock and payment logic

Every stock change is one conditional database statement inside a short transaction. All transactions use PostgreSQL’s default isolation level, READ COMMITTED, and no network call ever happens inside one.

The reserve steps, the payment update and the expiry query were tried on PostgreSQL 16 with a small Python script on 23 December 2026. With 1,000 buyers and 100 units, NAIVE created 1,000 orders, while ROW\_LOCK and ATOMIC each created exactly 100. These are correctness checks of the design, not benchmark results for the finished service.

### Reserve, step by step

The application creates the new order’s UUID first, then runs these steps in one transaction:

1. Look up the idempotency key. If it exists for this sale, return its order. If it exists for another sale, refuse with `IDEMPOTENCY_KEY_REUSED`.
2. Read the sale. If it isn’t open, or stock is 0, look up the key once more and return its order if it now exists. Otherwise refuse with `SALE_NOT_OPEN` or `SOLD_OUT`.
3. Insert the idempotency key with `ON CONFLICT DO NOTHING`. If nothing was inserted, a twin request won, so return the twin’s order.
4. Insert the order as RESERVED with `ON CONFLICT DO NOTHING`. If nothing was inserted, roll back and refuse with `ALREADY_ORDERED`.
5. Take one unit using the sale’s strategy. If none is left, roll back and refuse with `SOLD_OUT`.
6. Commit and return the order.

The second lookup in step 2 matters. Without it, a retry could be told “sold out” when its own twin had just bought the last unit.

The foreign key from `idempotency_keys` to `orders` must be `DEFERRABLE INITIALLY DEFERRED`, because the key is inserted before the order.

### Strategies

Each strategy is one class behind a `ReservationStrategy` interface, chosen by the sale’s `strategy` column.

| Strategy | How it takes a unit | Expected behaviour |
| --- | --- | --- |
| NAIVE | Reads stock, checks it in Java, writes back the value minus 1 | Oversells under load |
| ROW\_LOCK | Locks the sale row, checks stock, then reduces it | Correct; buyers wait in line for the lock |
| ATOMIC | One UPDATE that checks and reduces together | Correct; holds the lock for less time |
| REDIS (v2) | Redis script first, then ATOMIC | Correct; most sold-out requests skip the database |
| QUEUE (v2) | Request joins a stream, workers take units for a whole batch at once | Correct; the answer arrives a little later |

The ATOMIC statement:

```sql
UPDATE sales
SET available_stock = available_stock - 1
WHERE id = :saleId
  AND status = 'PUBLISHED'
  AND available_stock > 0 RETURNING available_stock + 1 AS unit_number;
-- 1 row changed: unit taken. 0 rows: refuse.
```

**ROW\_LOCK runs in a different order.** It must run `SELECT ... FOR UPDATE` on the sale before inserting the order. Inserting an order takes a shared lock on its sale row through the foreign key. If two requests both hold that lock and then ask for `FOR UPDATE`, they deadlock.

**NAIVE is for tests only.** It is available only for race sales and under the `loadtest` profile. The database refuses a SHOP sale with this strategy. The expiry job and cancellation skip NAIVE sales, because their stock numbers are already wrong. The expiry job also skips every race sale, because the race cleanup removes those.

### Payment callback

1. Check the signature. Reject the callback if it is wrong or more than 5 minutes old.
2. Start a transaction and move the payment from PENDING to SUCCEEDED or FAILED. If no row changed, it’s a duplicate, so return 200 and stop.
3. For a success, run the statement below. If one row changed, the order is paid.
4. If no row changed, the hold is over. Set the payment to REFUND\_DUE and leave the order alone.

```sql
UPDATE orders
SET status = 'PAID', paid_at = now()
WHERE id = :orderId
  AND status = 'RESERVED'
  AND expires_at > now();
```

A job runs every 10 seconds, asks the gateway to refund each REFUND\_DUE payment and marks it REFUNDED.

### Expiry job

This runs every second and handles up to 100 orders at a time, repeating until none are overdue:

```sql
WITH due AS (
  SELECT o.id
  FROM orders o
  JOIN sales s ON s.id = o.sale_id
  WHERE o.status = 'RESERVED'
    AND o.expires_at <= now()
    AND s.strategy <> 'NAIVE' AND s.purpose <> 'RACE'
  ORDER BY o.expires_at
  LIMIT 100
  FOR UPDATE OF o SKIP LOCKED
),
expired AS (
  UPDATE orders
  SET status = 'EXPIRED'
  WHERE id IN (SELECT id FROM due)
  RETURNING sale_id
)
UPDATE sales s
SET available_stock = s.available_stock + e.units
FROM (
  SELECT sale_id, count(*) AS units
  FROM expired
  GROUP BY sale_id
) e
WHERE s.id = e.sale_id;
```

Payment, expiry and cancellation all require the order to still be RESERVED. PostgreSQL locks the order row, so the first one to commit wins and the others change nothing.

### Version 2 rules

**Redis gate**

- One Lua script looks up the buyer in the sale’s list, checks stock, reduces it, and saves the buyer with their idempotency key. If the buyer is already listed with the same key, the request passes through to the database without reducing stock again.
- If the database step then fails, the application undoes the Redis change. After an expiry or cancellation commits, it also returns the unit and removes the buyer.
- A crash between the two steps can leave a unit held only in Redis. A check every 10 seconds compares Redis with the database and corrects a difference that appears twice in a row.
- If Redis is down, requests go straight to ATOMIC.

**Queue**

- The API adds the request to a Redis Stream and returns 202 with a ticket ID.
- Workers read in batches and acknowledge a message only after the database commit.
- A message may be delivered twice. The idempotency key makes the second delivery harmless.
- The requests of one batch for the same sale share one transaction. It locks the sale row, decides each request in order, inserts all keys and orders, and takes all units with one conditional UPDATE.
- If that transaction fails for any reason, nothing of it is saved, and the worker handles each of its requests alone.
- Every reservation of a QUEUE sale locks the sale row before its inserts, also when Redis is down. Otherwise a batch and a single request could deadlock.

## API specification

The API is JSON over HTTP under `/api`, and protected calls send `Authorization: Bearer <token>`. Times are ISO 8601 in UTC, and the frontend shows them in the buyer’s local time.

### Public and buyer endpoints

| Method and path | Access | Purpose | Success |
| --- | --- | --- | --- |
| POST `/api/auth/register` | Public | Create a buyer account | 201 |
| POST `/api/auth/login` | Public | Get a token | 200 |
| GET `/api/me` | Signed in | Current user | 200 |
| GET `/api/sales` | Public | Upcoming and open sales | 200 |
| GET `/api/sales/{id}` | Public | Sale, stock, phase and server time | 200 |
| POST `/api/sales/{id}/reserve` | Buyer | Hold one unit; needs `Idempotency-Key` | 201 new, 200 repeat |
| GET `/api/orders` | Buyer | Own orders, 20 per page; optional saleId filter, which the sale page uses to spot an existing order | 200 |
| GET `/api/orders/{id}` | Buyer | One order with its latest payment | 200 |
| POST `/api/orders/{id}/payments` | Buyer | Start a payment | 202 |
| POST `/api/orders/{id}/cancel` | Buyer | Release a hold | 200 |
| POST `/api/webhooks/payments` | Signed by gateway | Payment result | 200 |

### Admin endpoints

| Method and path | Purpose | Success |
| --- | --- | --- |
| GET and POST `/api/admin/products` | List or create products | 200, 201 |
| GET and POST `/api/admin/sales` | List all sales or create a draft | 200, 201 |
| PUT `/api/admin/sales/{id}` | Edit a draft | 200 |
| POST `/api/admin/sales/{id}/publish` | Also `/pause`, `/resume` and `/end` | 200 |
| GET `/api/admin/sales/{id}/stats` | Available, held, paid, expired, oversold | 200 |
| GET `/api/admin/metrics/live` | Last 60 one-second samples | 200 |
| GET and POST `/api/admin/test-runs` | List runs, or start one with a fresh sale | 200, 201 |
| GET `/api/admin/test-runs/{id}` | One run with samples and summary | 200 |
| POST `/api/admin/test-runs/{id}/finish` | Save the k6 summary and check stock | 200 |

The test-run endpoints exist only under the `loadtest` profile.

### Example: read a sale

```json
{
  "id": "7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11",
  "product": {
    "name": "Mechanical Keyboard",
    "description": "75% layout, hot-swappable",
    "imageUrl": "/images/keyboard.webp"
  },
  "pricePaise": 249900,
  "totalStock": 100,
  "availableStock": 37,
  "phase": "OPEN",
  "startsAt": "2027-01-10T06:30:00Z",
  "endsAt": "2027-01-10T07:30:00Z",
  "serverTime": "2027-01-10T06:31:12Z"
}
```

`phase` is one of UPCOMING, OPEN, SOLD\_OUT, PAUSED or ENDED. This response comes from an in-memory copy refreshed every second, so thousands of open pages don’t load the database.

### Example: reserve

```http
POST /api/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11/reserve
Authorization: Bearer <token>
Idempotency-Key: 0b9d3c5e-3f55-4c1c-8a57-8d4b1f2f9f10
```

```json
{
  "orderId": "c1a1b6de-57f4-4f4b-a7a5-3f0b2a5d9e21",
  "status": "RESERVED",
  "pricePaise": 249900,
  "expiresAt": "2027-01-10T06:36:12Z",
  "serverTime": "2027-01-10T06:31:12Z"
}
```

### Example: pay

The request body is `{"outcome": "SUCCESS"}`. Other values are FAIL, SLOW\_SUCCESS (answers after 10 seconds) and DUPLICATE (sends the success callback twice). The page then checks the order every second until its status changes.

The gateway’s callback carries `X-Timestamp` and `X-Signature`. The signature is an HMAC-SHA256 of the timestamp, a dot and the raw body.

### Errors

Every error uses the standard problem-details format plus a stable `code` that the frontend reads:

```json
{
  "title": "Sold out",
  "status": 409,
  "detail": "No units are left in this sale.",
  "code": "SOLD_OUT"
}
```

| Code | Status | When |
| --- | --- | --- |
| VALIDATION\_FAILED | 400 | A field is missing or invalid; lists the fields |
| BAD\_CREDENTIALS | 401 | Wrong email or password |
| UNAUTHENTICATED | 401 | Token missing or expired |
| BAD\_SIGNATURE | 401 | Callback signature is wrong or too old |
| FORBIDDEN | 403 | Wrong role |
| NOT\_FOUND | 404 | Doesn’t exist, or belongs to someone else |
| EMAIL\_TAKEN | 409 | Email already registered |
| SALE\_NOT\_OPEN | 409 | Before start, after end, or paused |
| SOLD\_OUT | 409 | No unit left |
| ALREADY\_ORDERED | 409 | Buyer already has a held or paid order; includes its ID |
| ORDER\_NOT\_PAYABLE | 409 | Order is not held, or its hold has ended |
| ORDER\_NOT\_CANCELLABLE | 409 | Order is not held |
| PAYMENT\_IN\_PROGRESS | 409 | A payment is already pending |
| INVALID\_SALE\_STATE | 409 | For example, publishing an ended sale |
| IDEMPOTENCY\_KEY\_REUSED | 422 | Key was already used for another sale |
| INTERNAL\_ERROR | 500 | Unexpected failure; never shows internal details |
| RACE\_BUSY | 409 | Another race is running |
| RATE\_LIMITED | 429 | Too many races started from one address |

## Frontend

The frontend has twelve routes. The race demo is what visitors should notice first, and the sale page has to stay clear in every state. It never decides stock or time itself; it shows what the server says.

### Routes

| Route | Access | What it shows |
| --- | --- | --- |
| `/` | Public | Race demo banner first, then cards for upcoming and open sales |
| /race, /race/:id | Public | Race demo, and a replay of one saved race |
| `/login`, `/register` | Public | Forms; return to the previous page after login |
| `/sales/:id` | Public, login to buy | Sale page |
| `/orders` | Buyer | Own orders |
| `/orders/:id` | Buyer | Checkout while held, receipt after payment |
| `/admin/sales` | Admin | All sales with status and actions |
| `/admin/sales/new` | Admin | Product and sale form |
| `/admin/sales/:id` | Admin | Edit a draft, or see stats once published |
| `/admin/runs` | Admin | Live view, saved runs and strategy comparison |

### Sale page states

| State | Button | Message |
| --- | --- | --- |
| Upcoming | Off: “Starts in 02:14” | Countdown and total stock |
| Open, signed out | On: “Log in to buy” | Remaining stock |
| Open, signed in | On: “Buy now” | Remaining stock |
| Sending | Off: “Reserving...” | None |
| Reserved | Goes to checkout | “Held for you until 12:06” |
| Already ordered | On: “View your order” | You already have a unit in this sale |
| Sold out | Off: “Sold out” | “Held units may come back if buyers don’t pay” |
| Paused | Off: “Paused” | Sales will continue soon |
| Ended | Off: “Sale ended” | None |
| Connection lost | On: “Try again” | Retries with the same idempotency key |

A sold-out page keeps checking stock, because an expired hold can put a unit back on sale.

### Checkout

- Shows the product, price, time left and the four test payment outcomes, labelled as a simulation.
- While payment is pending, the Pay and Cancel buttons are off and the page checks the order every second.
- A failed payment shows “Payment failed. Your unit is still held” with a retry button.
- When the timer reaches 0, the page asks the server for the final status before showing “Expired”.
- A refunded late payment shows “Your hold ended before the payment arrived, so it was refunded”.

### Load-test dashboard

- **Top row:** requests per second, successful holds, sold-out replies, errors, remaining stock and “Oversold by”.
- **Charts:** requests per second and p95 latency over time, on separate charts.
- **Comparison:** p50, p95 and p99 grouped by strategy, plus a table with throughput and oversold units.
- **Refresh:** every second while a run is active, otherwise only on page load.

### Rules for every screen

- Every page handles loading, empty, error and success states.
- The countdown uses the difference between `serverTime` and the device clock, worked out on every response.
- The idempotency key is created when Buy is pressed and kept until the server gives a definite answer.
- Status is never shown by colour alone.
- Every page works at 360 px wide and with a keyboard only.
- The token is kept in `sessionStorage`. This is simple but readable by injected scripts, so the app never renders raw HTML.

## Race demo page

This is the page that proves the project, so a visitor must understand it within 10 seconds without reading a paragraph. Its one memorable idea is the shelf: 10 lit shelves, one per unit. On the broken side buyers pile up on the same shelf, and on the fixed side each shelf holds exactly one.

![Race demo mockup with sample numbers](race-demo.png)

### Where visitors find it

- **Home page:** the first screen is a full-width race banner with the headline, the Start button and a replay of the latest race. Sale cards come below it.
- **Navigation:** “Watch the race” is the only filled button in the top bar on every public page.
- **Sale page:** a link under the Buy button reads “See how we stop double-selling”.
- **README:** the first thing is a short GIF of a race, followed by the live link.
- **Shared links:** the preview image shows the finished race with both totals.

### Layout

- **Desktop:** headline and button at the top left, then the two sides next to each other, equal in size. Both totals and all 20 shelves fit in a 1366 × 768 window without scrolling.
- **Phone:** the button stays at the top, then the broken side, then the fixed side. At 360 px both totals are visible together in a slim bar while the race plays.
- **Below the race:** “Why did this happen?”, with the read-then-write code and the single UPDATE side by side.

Leave room for 12 buyers on one shelf. A taller pile shows a count above it, such as “15 buyers”, and never runs off the page.

### Look

| Part | Value | Used for |
| --- | --- | --- |
| Night | #121A33 | Page background |
| Panel | #1C2750 | The two sides |
| Cream | #F7F1E3 | Main text |
| Soft blue | #B4BEDA | Secondary text |
| Marigold | #FFC145 | Start button and lit shelves only |
| Mint | #4FE0A0 | A buyer who rightly owns a unit |
| Coral | #FF6B78 | A buyer sold a unit that was already gone |
| Headline font | Bricolage Grotesque, bold | Headline and totals |
| Text font | Instrument Sans | Everything else |

- Totals are the largest thing on the page: at least 96 px on desktop and 56 px on a phone.
- Rightful owners are round and extra buyers are square, so the result is clear without colour.
- No gradients, glow, glass effects, stock photos or decorative icons. The pile-up is the decoration.
- Fonts are served from the app itself, so the page doesn’t change shape while loading.
- The shop uses the same fonts, with Cream as its background and Night as its text.

### Motion

| Time | What happens |
| --- | --- |
| 0 to 0.6 s | 100 buyers gather in a crowd below the shelves on both sides |
| 0.6 to 5.6 s | Each buyer jumps to the shelf they were sold, or turns hollow for “sold out”, in the order the server recorded |
| When a second buyer lands | That shelf changes from marigold to coral and its pile grows |
| 5.6 to 6.2 s | Totals settle and the verdict appears on each side |

- Only position and opacity are animated, using the browser’s Web Animations API. The target is 60 frames per second on a mid-range phone.
- The replay can be paused, skipped to the end or played again.
- Visitors who ask their device for less motion see the finished result at once.
- The home banner plays once when it comes into view and never loops.

### Words on the page

| Moment | Text |
| --- | --- |
| Headline | Can two people buy the same unit? |
| Button | Start the race |
| While the server runs | Racing on the server... |
| Replay label | Slowed down so you can follow it. Real time: \[measured\] ms |
| Broken side result | \[N\] orders for 10 units. Oversold by \[N − 10\] |
| Fixed side result | 10 orders for 10 units. Every unit has one owner |
| Broken side got lucky | No overselling this time. This bug depends on timing, so run it again |
| Another race is running | Someone else is racing. Here is the latest result |
| Shelf details | Buyers \[A\], \[B\] and \[C\] all read stock as 7, so each was sold unit 7 |

### How the server runs a race

1. Create two hidden sales with 10 units each, one NAIVE and one ATOMIC.
2. Pick 100 of the prepared race buyers and shuffle them once. Both sides use this order.
3. Run the NAIVE side, then the ATOMIC side. Each starts all 100 attempts together through the normal reservation service.
4. For each attempt, record the buyer, result, unit number and finish time. The unit number is the stock value the strategy saw before taking the unit.
5. Count the orders in the database and check them against the recorded results.
6. Save the race and return everything in one response. The browser then plays it back.

The two sides run one after the other so they don’t slow each other down. The page replays them together and says so.

A Python trial of these steps ran 50 races on PostgreSQL 16 with 10 connections on 23 December 2026. The broken side sold between 45 and 91 orders, with a median of 62, and oversold every time. The fixed side gave 10 orders on 10 different shelves in all 50. The finished Java service may show different totals on the broken side.

### Race API

| Method and path | Purpose | Success |
| --- | --- | --- |
| POST `/api/races` | Run a race and return its result | 201 |
| GET `/api/races/latest` | Latest saved race, for the home banner | 200 |
| GET `/api/races/{id}` | One race, for its share link | 200 |

```json
{
  "id": "5b0c1c1e-7c0f-4d8e-9d50-2f5a1f3f8a10",
  "buyers": 100,
  "units": 10,
  "sides": [
    {
      "strategy": "NAIVE",
      "orders": 62,
      "oversoldBy": 52,
      "durationMs": 180,
      "attempts": [
        { "buyer": 48, "result": "RESERVED", "unit": 7, "atMs": 12 },
        { "buyer": 12, "result": "SOLD_OUT", "unit": null, "atMs": 171 }
      ]
    }
  ]
}
```

The numbers above are examples. A real response has both sides and all 100 attempts for each.

### Limits that keep it safe

- One race runs at a time. A second request gets 409 `RACE_BUSY`, and the page plays the latest race.
- Each visitor address can start 5 races a minute. After that the answer is 429 `RATE_LIMITED`, with the wait time.
- The buyer and unit counts are fixed on the server, so a request can’t ask for more.
- Races use their own pool of 10 database connections, so shoppers never wait for them.
- Race sales can’t be reached through the normal sale endpoints.
- An hourly job deletes race sales and orders older than 1 hour. Saved results stay for share links.

### Visual checks

- Someone who has never seen the project can say what went wrong on the broken side after one race.
- Screenshots at 360, 768 and 1366 px match the mockup’s layout, with nothing cut off or overlapping.
- Text contrast is at least 4.5 to 1, and the whole page works with a keyboard.
- The totals can be read from across a room when shown on a projector.

## Load testing

Five k6 scenarios prove the rules, and the first one also produces the latency numbers for the resume. Each run uses a fresh sale, so earlier runs can’t affect it.

| Scenario | What it does | Must be true at the end |
| --- | --- | --- |
| Rush | 10,000 buyers try once each for 100 units, 500 at a time | Exactly 100 orders in fixed strategies |
| Big rush | 10,000 buyers try once each for 10,000 units, 500 at a time, so every request is a sale | Exactly 10,000 orders in fixed strategies |
| Retry storm | 2,000 buyers send the same request 5 times in parallel | At most one order per buyer; 100 in total |
| Expiry churn | 5-second holds for 60 seconds; about half the buyers pay | Stock rule difference is 0 |
| Late payment | 5-second holds with slow payments | Every late success is refunded; no expired order becomes paid |

### How a run works

1. `load/run.sh rush ATOMIC` logs in as admin and creates a test run with a fresh sale.
2. k6 runs the scenario with tokens prepared in advance.
3. k6 writes its summary to a file.
4. The script posts that file to `/finish`, and the server runs the stock rule query and saves the result.

### Rules for fair numbers

- Create the 10,000 test users and tokens before the test. BCrypt is slow by design, so logging in during a run would measure password hashing instead of stock handling.
- Tell k6 that 201 and 409 are expected answers, or it will count “sold out” as a failure.
- Run each strategy 3 times after a short warm-up and report the median.
- Report successful and sold-out latency separately, because a refusal is much cheaper than a sale.
- Take final latency from k6. The dashboard’s live figures are for watching only.
- Record the CPU, memory, database pool size and number of parallel users with every run.
- k6 and the server share one laptop, so use results to compare strategies and not as a claim about production capacity.
- After the main comparison, repeat ATOMIC with pool sizes of 10, 20 and 50 to see where waiting happens.

### Results table for the README

| Strategy | Oversold by | Requests/s | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | --- | --- | --- | --- | --- |
| NAIVE |  |  |  |  |  |
| ROW\_LOCK |  |  |  |  |  |
| ATOMIC |  |  |  |  |  |

Leave this empty until real runs fill it.

## Repository, configuration and security

Everything lives in one repository, grouped by feature so each folder matches a feature in this spec.

### Structure

```text
flash-sale/
  AGENTS.md               rules for the coding agent
  README.md               setup, architecture, results
  docker-compose.yml      PostgreSQL, backend, frontend
  .env.example            every setting, with no real secrets
  docs/
    SPEC.md               this document
    DECISIONS.md          one short entry per design choice
  backend/
    pom.xml
    src/main/java/com/flashsale/
      auth/               F1
      catalog/            F2, F3: products and sales
      reservation/        F4, F5: service and strategies
      order/              F7, F8: orders, expiry job
      payment/            F6: gateway, callback, refunds
      race/               F11: race runner, saved races, cleanup
      loadtest/           F9: runs, metrics, test users
      common/             errors, security, clock
    src/main/resources/db/migration/
    src/test/java/com/flashsale/
  frontend/
    src/
      api/                typed API calls and error codes
      components/         shared UI
      features/           race, auth, sales, orders, admin, runs
      lib/                countdown, money, server time
  load/
    scenarios/            rush, retry, expiry, late payment
    run.sh
    results/
```

### Settings

| Variable | Purpose | Local default |
| --- | --- | --- |
| DB\_URL, DB\_USER, DB\_PASSWORD | Database connection | Set in Docker Compose |
| DB\_POOL\_SIZE | Maximum database connections | 10 |
| JWT\_SECRET | Signs login tokens | None; startup fails if missing |
| PAYMENT\_SECRET | Signs payment callbacks | None; startup fails if missing |
| ADMIN\_EMAIL, ADMIN\_PASSWORD | First admin account | None |
| FRONTEND\_ORIGIN | The only origin allowed by CORS | http://localhost:5173 |
| SPRING\_PROFILES\_ACTIVE | `loadtest` turns on test tools | Empty |

### Security rules

- All SQL uses named parameters, never joined strings.
- Every order query filters by the signed-in user’s ID.
- Prices always come from the database, never from the request.
- Passwords, tokens and callback secrets never appear in logs.
- The `loadtest` profile must be off in any public deployment.
- Real secrets stay in `.env`, which Git ignores.

### Logging

Every request gets an ID that appears in each log line and in error responses. Log order and payment status changes with the order ID and sale ID. Don’t log each sold-out reply, because that would slow the load test.

## Build plan

The agent builds one phase at a time and stops at each check. Version 1 is finished after phase 8, and that is enough to put on a resume.

| Phase | Build | Check before moving on |
| --- | --- | --- |
| 0. Setup | Repository, Docker Compose, Flyway, health check, empty React app | One command starts everything on a clean machine |
| 1. Accounts and sales | F1, F2 and the public sale endpoints | Role and sale-state tests pass |
| 2. Break it | Reserve endpoint with NAIVE, test-run endpoints, test users, rush scenario | A saved run shows overselling |
| 3. Fix it | ROW\_LOCK, ATOMIC, F4 and F5 | 1,000 parallel requests give exactly 100 orders; retry storm passes |
| 4. Pay and expire | F6 and F7 | Payment against expiry test passes 100 times in a row |
| 5. Buyer screens | F3, checkout and F8 | Every sale page state checked by hand at 360 px |
| 6. Race demo | F11, home page banner and share links | 50 races in a row are correct on the fixed side; every visual check passes |
| 7. Admin and dashboard | F2 screens and F9 | A run appears live and is saved |
| 8. Results | 3 runs per strategy, README, demo video, deployment | Results table filled with measured numbers |
| 9. Redis (v2) | REDIS strategy and its recovery check | Stopping Redis mid-test never oversells |
| 10. Queue (v2) | QUEUE strategy and ticket page | Killing a worker mid-test loses no request |
| 11. Big sale | Big rush scenario; the QUEUE worker saves batches | One failing request in a batch changes nothing for the others; big rush gives exactly 10,000 orders |
| 12. Three servers | A load balancer and three copies of the backend, for tests only | Killing one server mid-test loses no order and sells no unit twice |

### Rules for the coding agent

Copy these into `AGENTS.md`:

```text
1. Read docs/SPEC.md before every phase. If the code and the spec
   disagree, stop and ask.
2. Build only the current phase. Don't add features, tables or
   libraries that the spec doesn't mention.
3. Write the test for each "Done when" line, and see it fail before
   writing the code that makes it pass.
4. Run concurrency tests on real PostgreSQL with Testcontainers.
   Never use H2 or mocks for them.
5. Never fix a concurrency bug with synchronized, a Java lock, a sleep
   or a retry loop. The database must enforce the rule.
6. Use JdbcClient and explicit SQL. Don't add JPA or Hibernate.
7. Check the Spring Boot 4.2 docs, because many examples are for 3.x.
8. Never invent benchmark numbers. Leave them empty until measured.
9. End each phase with: what changed, the tests run and their results,
   and three questions Sagar should be able to answer.
```

### First prompt

```text
Read docs/SPEC.md and AGENTS.md fully. We are starting phase 0 only.

First, list anything in the spec that is unclear, contradictory or
out of date for Spring Boot 4.2. Then show me your plan for phase 0
as a list of files. Wait for my approval before writing code.
```

### Deployment

The public site shows the race demo and the shop, and the admin login isn’t shared. It runs with the `loadtest` profile off. All benchmarks run locally, because a small free server would measure its own limits instead of the strategies. A free server may also go to sleep, so held units can return late there; a late payment is still refused, because the payment step checks the time itself.

## What Sagar must own

Write the three strategy classes and the expiry query by hand, even though the agent writes the rest. They are a small part of the code and will draw most of the interview questions.

Before calling version 1 finished, answer each of these aloud without notes:

- [ ] Why does the naive version oversell, step by step?
- [ ] Why does one UPDATE with a condition fix it?
- [ ] What does `FOR UPDATE` lock, and when is the lock released?
- [ ] How could the row lock version deadlock, and what prevents it?
- [ ] What happens when the same request arrives twice at the same moment?
- [ ] What happens when payment and expiry happen at the same moment?
- [ ] Why refund a late payment and not reopen the order?
- [ ] What does `SKIP LOCKED` do if two servers run the expiry job?
- [ ] Where is the bottleneck, and which measurement shows it?
- [ ] What would change with 100 products, or with 10 servers?

### Resume line to fill in after testing

Built a flash-sale service in Java and PostgreSQL that handled 10,000 purchase attempts for 100 units with 0 oversold, where the naive version oversold by \[X\]. Compared \[N\] locking strategies and measured p99 latency of \[Y\] ms for the best one.
