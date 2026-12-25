# Flash sale

100 units, 10,000 buyers, and no unit is ever sold twice. This Java and React service sells the same stock in five different ways and measures each one. The first way is broken on purpose.

The hard part is selling fast: every buyer needs the same database row. One correct `UPDATE` manages 448 sales a second on a laptop, and saving waiting orders in batches manages 3,223. Killing one of three servers in the middle of a sale loses no order.

![A race between the broken and the fixed checkout](docs/race.gif)

*A real race, slowed down: 100 buyers want 10 units. The broken checkout made 88 orders and the fixed one exactly 10.*

**[Watch the one-minute demo](docs/demo.mp4)**

## Results

### When every request is a sale

10,000 buyers want 10,000 units of one product, 500 buyers at a time. All of them need the same database row.

| Strategy | Sales/s | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| ROW_LOCK | 294 | 1,661 | 1,910 | 2,150 |
| ATOMIC | 448 | 1,113 | 1,182 | 1,216 |
| REDIS | 449 | 1,131 | 1,238 | 1,281 |
| QUEUE, one order per transaction | 192 | 2,589 | 2,772 | 2,883 |
| **QUEUE, up to 50 orders per transaction** | **3,223** | 127 | 231 | 245 |

Every run ended with exactly 10,000 orders.

- **One `UPDATE` is correct, but slow here.** Each sale locks the row until its commit is safely on disk, so sales can only finish one after another. With that wait for the disk turned off as an experiment, ATOMIC went from 448 to between 1,600 and 2,200 a second.
- **Redis doesn't help.** It is good at turning buyers away, and here nobody is turned away.
- **Batches do.** The queue worker saves up to 50 orders with one commit, about 7 times as many sales a second as ATOMIC. Its limit in this test is partly the buyers, who ask for their result only every 100 ms.

### When a server dies in the middle of the sale

The same sale on three servers behind a load balancer. One server is killed after about 2,000 orders, and buyers who got no answer send the same request again.

| Strategy | Requests sent again | Orders | Sold twice or lost | Longest wait (s) |
| --- | ---: | ---: | ---: | ---: |
| ROW_LOCK | 169 | 10,000 | 0 | 3.7 |
| ATOMIC | 194 | 10,000 | 0 | 4.3 |
| REDIS | 183 | 10,000 | 0 | 3.6 |
| QUEUE (3 runs) | 18 to 43 | 10,000 | 0 | 1.5 to 14.4 |

QUEUE has the longest wait, because another worker takes over a dead worker's requests only after 10 seconds.

### When almost everybody is refused

10,000 buyers try once each to buy one of 100 units, 500 at a time.

| Strategy | Oversold by | Requests/s | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| NAIVE | **1,021** | 3,291 | 36 | 1,021 | 1,118 |
| ROW_LOCK | 0 | 9,936 | 31 | 176 | 341 |
| ATOMIC | 0 | 10,742 | 33 | 134 | 235 |
| REDIS | 0 | 21,371 | 15 | 31 | 57 |
| QUEUE | 0 | 3,713 | 131 | 162 | 178 |

- **NAIVE** sold 1,021 units that don't exist. It is slow as well, because more than 1,000 buyers write the same row one after another.
- **ATOMIC** beats **ROW_LOCK** because it locks the sale only for its last step, so buyers wait less.
- **REDIS** answers about twice as many requests, because most refusals never reach the database.
- **QUEUE** makes everybody wait for the worker, also for a "no".

A refusal is much cheaper than a sale, so here are both on their own:

| Strategy | Sale p50 (ms) | Sale p95 (ms) | Refusal p50 (ms) | Refusal p95 (ms) |
| --- | ---: | ---: | ---: | ---: |
| NAIVE | 968 | 1,127 | 35 | 321 |
| ROW_LOCK | 148 | 292 | 31 | 100 |
| ATOMIC | 102 | 198 | 33 | 97 |
| REDIS | 287 | 446 | 15 | 29 |
| QUEUE | 134 | 144 | 131 | 161 |

So the best strategy depends on the sale: REDIS for few units and a big crowd, QUEUE when there is a lot to sell, and ATOMIC when simple is good enough.

ATOMIC again, with more database connections:

| Connections | Requests/s | p50 (ms) | p95 (ms) | p99 (ms) |
| ---: | ---: | ---: | ---: | ---: |
| 10 | 10,791 | 32 | 143 | 258 |
| 20 | 10,519 | 32 | 142 | 252 |
| 50 | 7,872 | 41 | 172 | 328 |

More connections don't help. Requests do wait for a connection: with 10 of them, 190 of the service's 200 request threads were waiting for one. But every buyer in a sale needs the same row, so extra connections mostly wait for each other. With 10 connections they spent about an eighth of their busy time waiting for locks, and with 50 about half.

**How this was measured:** on a laptop with an Intel Core i7-13650HX (20 threads) and 15 GB of memory, on 24 and 25 December 2026, after a warm-up. Numbers are the median of 3 runs, except in the test with the killed server, with 10 database connections unless the table says otherwise. k6 and the service share that computer, so use these numbers to compare the strategies, not as a promise about a real server. Latency is the time until a buyer has a final answer; for QUEUE that includes asking for the result every 100 ms. Each run and its settings are saved in [load/results](load/results). Its `early` folder holds older runs, including the ones with one order per transaction.

## How a unit is sold

Every reservation is one short database transaction. It stores the request's ID, creates the order and takes the unit, and either all of that is saved or none of it. The strategies differ only in how they take the unit:

| Strategy | How it takes a unit |
| --- | --- |
| NAIVE | Reads the stock, checks it in Java, writes the new number. Two buyers can read the same number, so both get the same unit. |
| ROW_LOCK | Locks the sale's row first, so buyers pass one at a time. |
| ATOMIC | One `UPDATE ... WHERE available_stock > 0` checks and takes the unit together. |
| REDIS | A script in Redis turns most buyers away once the stock is gone. Everyone else goes through ATOMIC. |
| QUEUE | The buyer gets a ticket at once. A worker takes up to 50 requests in order and saves their orders in one transaction. |

The database also enforces the other rules:

- **One order per buyer:** a unique index allows one held or paid order per buyer and sale.
- **Safe retries:** each press of Buy has its own ID, so a request that arrives twice gets the same order.
- **Payment or expiry, never both:** each one changes the order only while it is still held, so the first to commit wins. A payment that comes too late is refunded.

If Redis stops, REDIS and QUEUE sales go straight to PostgreSQL and still never oversell.

## The hard parts

- **One bad request in a batch.** A transaction is all or nothing, so one request that fails would undo the other 49. The worker then handles each of them alone. A test puts a failing request in the middle of a batch.
- **A deadlock between a batch and a single request.** If Redis dies, a buyer sends a request again that a worker already has. Each side could then hold what the other needs. Both now lock the sale first. Without that, the test fails with PostgreSQL's `deadlock detected`.
- **A deadlock between expiry and ROW_LOCK.** The first design locked orders and then the sale, while buyers did it the other way round. A test found it, and the fix is again one fixed order.
- **A server that dies after saving but before answering.** The buyer can't know whether they have a unit. The same request ID gives them the order that was already saved.
- **Redis and PostgreSQL disagree after a crash.** A check every 10 seconds compares both and repairs a difference it sees twice in a row.

## Architecture

```mermaid
flowchart LR
  browser["React app"] -->|"JSON with a login token"| app["Spring Boot app"]
  app -->|"every sale is decided here"| db[("PostgreSQL")]
  app -.->|"gate and queue, optional"| redis[("Redis")]
  gateway["Fake payment gateway, part of the app"] -->|"signed callback"| app
  k6["k6 load test"] -->|"10,000 buyers"| app
```

- **Backend:** Java 21, Spring Boot 4.2, plain SQL through JdbcClient, Flyway migrations
- **Frontend:** React, TypeScript, Vite, Tailwind CSS, TanStack Query
- **Tests:** JUnit with real PostgreSQL and Redis from Testcontainers, and k6

[docs/SPEC.md](docs/SPEC.md) is the full design. [docs/DECISIONS.md](docs/DECISIONS.md) lists the choices made while building it.

## Run it

You need Docker with Compose. Ports 5173, 8080 and 5432 must be free.

```bash
cp .env.example .env
```

Fill in four values in `.env`: `JWT_SECRET` and `PAYMENT_SECRET` (run `openssl rand -hex 32` once for each), `ADMIN_EMAIL` and `ADMIN_PASSWORD`. Then:

```bash
docker compose up --build
```

Open http://localhost:5173 and press **Watch the race**. Use `localhost`, not `127.0.0.1`, because the backend accepts browser calls only from `FRONTEND_ORIGIN`.

To try the shop:

1. Log in with your admin account and choose **Sales**, then **New sale**. Save the draft and publish it.
2. Log out, create a buyer account and buy a unit. The checkout lets you choose how the simulated payment ends.

Press Ctrl+C to stop. `docker compose down` removes the containers and keeps the data. Adding `-v` **deletes the database** too.

## Run a load test

Set `SPRING_PROFILES_ACTIVE=loadtest` in `.env` and start the service again. You need `python3`; k6 runs from its Docker image if it isn't installed.

```bash
load/run.sh rush ATOMIC
```

| Scenario | What happens |
| --- | --- |
| `rush` | 10,000 buyers try once each for 100 units |
| `big-rush` | 10,000 buyers try once each for 10,000 units |
| `retry` | 2,000 buyers send the same request 5 times in parallel |
| `expiry` | Holds last 5 seconds, about half the buyers pay, and units go back on sale for a minute |
| `late-payment` | Every payment arrives after its hold has ended |

The strategy is `NAIVE`, `ROW_LOCK`, `ATOMIC`, `REDIS` or `QUEUE`. The script checks the stock in the database afterwards and prints PASS or FAIL for each rule. To watch a run live, log in as the admin and open **Load tests**.

This one starts three servers behind a load balancer and kills one during a `big-rush`:

```bash
load/kill-server.sh QUEUE
docker compose up -d --remove-orphans    # back to one server
```

## Run the tests

You need a JDK (21 or newer) and Docker. The tests start their own PostgreSQL and Redis.

```bash
cd backend
./mvnw test
```

## Develop without rebuilding images

You also need Node.js 22.12 or newer. Run each part in its own terminal:

```bash
docker compose up db
docker run --rm -p 127.0.0.1:6379:6379 redis:8-alpine    # optional
cd backend && set -a && . ../.env && set +a && ./mvnw spring-boot:run
cd frontend && npm install && npm run dev
```

The backend doesn't read `.env` by itself, so the third line loads it first.

## Put it online

- Leave `SPRING_PROFILES_ACTIVE` empty. The load-test tools must never be public.
- Create new secrets and a strong admin password.
- Serve both parts over https. Browsers let the shop create request IDs only on https or localhost.
- Set `FRONTEND_ORIGIN` to the site's address and `VITE_API_URL` to the backend's address, then build the frontend image. Both addresses are copied into it.
- Put the backend behind the hosting provider's proxy. It reads each visitor's address from there to limit races to 5 a minute.
- Redis is optional.

## Folders

- `backend/`: Spring Boot application, one package per feature
- `frontend/`: React application
- `load/`: k6 scenarios, the script that runs them, and the results
- `docs/`: specification, decisions, race GIF and demo video
