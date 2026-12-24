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
