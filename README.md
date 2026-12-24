# Flash sale

100 units, 10,000 buyers, and no unit is ever sold twice. This Java and React service sells the same stock in five different ways and measures each one. The first way is broken on purpose.

![A race between the broken and the fixed checkout](docs/race.gif)

*A real race, slowed down: 100 buyers want 10 units. The broken checkout made 88 orders and the fixed one exactly 10.*

**[Watch the one-minute demo](docs/demo.mp4)**

## Results

10,000 buyers try once each to buy one of 100 units, 500 at a time. Each number is the median of 3 runs.

| Strategy | Oversold by | Requests/s | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: | ---: |
| NAIVE | **1,065** | 3,241 | 35 | 1,014 | 1,073 |
| ROW_LOCK | 0 | 9,531 | 30 | 202 | 387 |
| ATOMIC | 0 | 11,060 | 32 | 129 | 224 |
| REDIS | 0 | 20,589 | 15 | 28 | 55 |
| QUEUE | 0 | 1,347 | 327 | 517 | 646 |

- **NAIVE** sold 1,065 units that don't exist. It is slow as well, because more than 1,000 buyers write the same row one after another.
- **ATOMIC** beats **ROW_LOCK** because it locks the sale only for its last step, so buyers wait less.
- **REDIS** answers almost twice as many requests, because most refusals never reach the database.
- **QUEUE** is the slowest on purpose. One worker handles requests in order, about 1,350 a second. In return, a rush uses only one database connection.

A refusal is much cheaper than a sale, so here are both on their own:

| Strategy | Sale p50 (ms) | Sale p95 (ms) | Refusal p50 (ms) | Refusal p95 (ms) |
| --- | ---: | ---: | ---: | ---: |
| NAIVE | 993 | 1,084 | 34 | 240 |
| ROW_LOCK | 169 | 312 | 30 | 109 |
| ATOMIC | 107 | 183 | 32 | 98 |
| REDIS | 252 | 444 | 15 | 27 |
| QUEUE | 236 | 430 | 327 | 517 |

REDIS is the fastest at saying no, but its 100 sales take longer than with ATOMIC. The gate itself isn't slow: with only 100 buyers, and so no refusals, a sale takes about 100 ms with either strategy. In the rush, the sales share the computer with about 20,000 refusals a second.

ATOMIC again, with more database connections:

| Connections | Requests/s | p50 (ms) | p95 (ms) | p99 (ms) |
| ---: | ---: | ---: | ---: | ---: |
| 10 | 10,791 | 32 | 143 | 258 |
| 20 | 10,519 | 32 | 142 | 252 |
| 50 | 7,872 | 41 | 172 | 328 |

More connections don't help. Requests do wait for a connection: with 10 of them, 190 of the service's 200 request threads were waiting for one. But every buyer in a sale needs the same row, so extra connections mostly wait for each other. With 10 connections they spent about an eighth of their busy time waiting for locks, and with 50 about half.

**How this was measured:** on a laptop with an Intel Core i7-13650HX (20 threads) and 15 GB of memory, on 24 December 2026, after a warm-up, with 10 database connections unless the table says otherwise. k6 and the service share that computer, so use these numbers to compare the strategies, not as a promise about a real server. Latency is the time until a buyer has a final answer; for QUEUE that includes asking for the result every 100 ms. Each run and its settings are saved in [load/results](load/results). Its `early` folder holds older runs from before the code was finished.

## How a unit is sold

Every reservation is one short database transaction. It stores the request's ID, creates the order and takes the unit, and either all of that is saved or none of it. The strategies differ only in how they take the unit:

| Strategy | How it takes a unit |
| --- | --- |
| NAIVE | Reads the stock, checks it in Java, writes the new number. Two buyers can read the same number, so both get the same unit. |
| ROW_LOCK | Locks the sale's row first, so buyers pass one at a time. |
| ATOMIC | One `UPDATE ... WHERE available_stock > 0` checks and takes the unit together. |
| REDIS | A script in Redis turns most buyers away once the stock is gone. Everyone else goes through ATOMIC. |
| QUEUE | The buyer gets a ticket at once. A worker takes requests in order and uses ATOMIC. |

The database also enforces the other rules:

- **One order per buyer:** a unique index allows one held or paid order per buyer and sale.
- **Safe retries:** each press of Buy has its own ID, so a request that arrives twice gets the same order.
- **Payment or expiry, never both:** each one changes the order only while it is still held, so the first to commit wins. A payment that comes too late is refunded.

If Redis stops, REDIS and QUEUE sales go straight to PostgreSQL and still never oversell.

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
| `rush` | 10,000 buyers try once each |
| `retry` | 2,000 buyers send the same request 5 times in parallel |
| `expiry` | Holds last 5 seconds, about half the buyers pay, and units go back on sale for a minute |
| `late-payment` | Every payment arrives after its hold has ended |

The strategy is `NAIVE`, `ROW_LOCK`, `ATOMIC`, `REDIS` or `QUEUE`. The script checks the stock in the database afterwards and prints PASS or FAIL for each rule. To watch a run live, log in as the admin and open **Load tests**.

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
