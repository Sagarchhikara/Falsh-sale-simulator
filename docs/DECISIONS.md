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
