# Decisions

## Phase 0

- **Java 21 is the target.** The Docker image runs Java 21. The Maven build also works on newer JDKs.
- **PostgreSQL 16**, the version used for the design trial in the spec.
- **Compose has local-only database defaults**, so phase 0 starts with one command and no `.env`. Ports are open to this computer only.
- **Secrets are enforced when first used:** `JWT_SECRET` in phase 1, `PAYMENT_SECRET` in phase 4.
- **The browser calls the backend directly, using CORS.** `VITE_API_URL` was added to the settings because the browser needs the backend's address.
- **nginx serves the built frontend in Docker**, on port 5173. The Vite dev server is for development.
- **Health shows component names and statuses only**, because full details reveal versions and disk paths.
- **The page checks `/actuator/health/liveness`, not `/actuator/health`.** With PostgreSQL down, the full check waited 30 seconds for a connection, so the page wrongly reported the backend as unreachable.
- **Libraries and feature folders are added when first used.**
- **Migration V1 creates no tables.** It proves that Flyway runs. Feature tables start at V2.

## Phase 1

- **Spring Security with its built-in JWT support** handles login tokens and roles. The spec names no library; Sagar approved this one.
- **Passwords are limited to 72 bytes**, because BCrypt can't use more.
- **Login checks a hash even when the email is unknown**, so response time doesn't reveal which emails exist.
- **A role change or deleted account takes effect when the token expires**, at most 2 hours later. That is the price of not reading the database on every request.
- **A draft may have 0 stock but never an end time before its start**, because the database rule on dates applies to drafts too. Publishing checks the stock.
- **A draft can't be ended.** Only published and paused sales can.
- **Status changes are one UPDATE with the allowed status in its WHERE clause**, so two parallel requests can't both succeed.
- **`GET /api/sales` lists upcoming, open and sold-out sales.** Paused and ended sales still open by their link.
- **`GET /api/admin/sales/{id}/stats` waits for phase 2**, because it counts rows in the `orders` table.
- **Other 4xx errors that Spring finds itself**, such as a wrong HTTP method, use the code `VALIDATION_FAILED`, because the spec has no code for them.

## Phase 2

- **The agent wrote the strategy classes and the expiry query too.** AGENTS.md rule 10 reserved them for Sagar, who lifted that rule for this build on 24 December 2026.
- **Starting a test run returns the login tokens of all its buyers**, so no login happens during a run. Nobody can log in as a test user, because no password matches their stored hash.
- **k6 runs from its Docker image** when it isn't installed.
- **The product behind races and load tests is hidden** from the admin's product list, and the admin's sale list shows shop sales only.

## Phase 3

- **`ReservationStrategy` has two methods.** ROW_LOCK must lock the sale before the order is inserted, and the other strategies must not, so `beforeInserts` does nothing unless a strategy needs it.

## Phase 4

- **The expiry query differs from the one in the spec.** The spec locks the orders first and the sale second, while ROW_LOCK does the opposite. A test showed that the two can deadlock. Expiry and cancellation now lock the sale first and handle one sale per transaction.
- **That lock is `FOR NO KEY UPDATE`**, so buyers can still insert orders for the sale while units are being returned.
- **A refund may be requested twice**, if the app stops between asking the gateway and saving the answer. Real gateways accept a repeated request with the same reference.

## Phase 5

- **Requests fail at once when the browser is offline.** By default the query library waits and sends them later. A press of Buy could then buy a unit minutes after the visitor gave up.
- **If the browser blocks storage, the app keeps the login in memory**, so the public pages still work. The login then ends when the page is reloaded.
- **The fonts are npm packages** (`@fontsource-variable`), so the app serves them itself.

## Phase 6

- **An index allows only one running race.** A race is saved without a result while it runs, and `one_running_race` permits one such row. This also works with several servers, which a Java lock would not.
- **A race opens its 10 database connections before it starts.** Otherwise the first race after a quiet time ran on one or two connections and barely oversold.
- **The race shows buyers in the order they finished**, not sorted by time, because many finish within the same millisecond.
- **Every race link has the same preview image**, taken from one real race. A picture for each race would need a server that draws pages.
- **The visitor's address comes from `X-Forwarded-For` only if a private address sent the request**, as a hosting provider's proxy does. Otherwise visitors could get around the limit of 5 races a minute.

## Phase 7

- **The dashboard asks for new numbers every second, even when no run is active.** The spec says only during a run, but a rush with ATOMIC lasts 1 to 2 seconds and could be missed completely.

## Phase 8

- **The benchmarks ran after phase 10**, so all five strategies were measured on the same code.
- **Latency is the time until a buyer has a final answer.** For QUEUE this includes asking for the result every 100 ms.
- **The pool stays at 10 database connections.** In the tests, 20 were no faster and 50 were about a quarter slower.

## Phase 9

- **Redis keeps a list of buyers for each sale and no separate stock number.** The units left are the total stock minus the number of buyers listed, so the two can't disagree.
- **PostgreSQL still decides.** A buyer whom Redis lets through runs the full ATOMIC reservation. A wrong list can cause a wrong "sold out" for a few seconds, but never an oversold unit.
- **Requests before the start time skip Redis**, so they can't take places from real buyers.
- **Redis hears about an ended hold only after the database commits.** If that message is lost, the check every 10 seconds repairs the list.
- **When Redis is down, one request per second tries it again** and all others go straight to the database.
- **Redis isn't part of the health check**, because the shop works without it.
- **One known limit:** when a REDIS sale is full, a late repeat of a request whose hold already ended hears "sold out" and not that its order expired.

## Phase 10

- **`GET /api/tickets/{ticketId}` is a new endpoint.** The spec asks for a ticket but names no address for its result. It answers 202 while the request waits, and after that exactly what `reserve` would have answered.
- **The ticket is the message's ID in the Redis Stream**, and the buyer's ID is part of the name of the saved answer, so a ticket is useless to anyone else.
- **A lost ticket is answered with 404, and the client sends the same request again.** Its idempotency key makes that safe.
- **Each running copy of the app has one worker.** Another worker takes over any request that was left without an answer for 10 seconds.
- **Redis writes its changes to disk every second**, so a restart keeps the waiting requests.
- **One known limit:** Redis can lose its last second of changes when it restarts. A request that was already refused may then be handled again. If a unit has come back in the meantime, that buyer gets a hold they don't know about, and it expires like any other.

## Phase 11

- **A sale with 10,000 units showed what 100 units hide.** With 100 units, 99 of 100 answers are refusals. When every answer is a sale, ATOMIC falls to about 450 a second, because each commit waits for the disk while it holds the sale's row.
- **The QUEUE worker decides a whole batch in Java, but only while it holds the lock on the sale.** The unique indexes and `available_stock >= :units` still refuse a wrong decision.
- **A batch that fails is repeated one request at a time.** That is slower but simple, and it only happens after an error.
- **QUEUE sales now lock like ROW_LOCK when a request comes without the queue.** With ATOMIC, a batch and a single copy of the same request deadlocked in a test.
- **The batch size stays at 50.** Other sizes weren't measured.

## Phase 12

- **The load balancer is only for tests.** The normal setup still has one server.
- **It doesn't repeat purchases by itself.** The buyer's page does that, with the same request ID.
- **Known limits with several servers:** each one has its own live numbers and its own limit of 5 races a minute, so the dashboard can be incomplete during such a test.
