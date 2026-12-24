# Flash sale

A Java and React service that sells 100 units to 10,000 buyers and never sells one twice.
The full design is in [docs/SPEC.md](docs/SPEC.md), and choices made along the way are in [docs/DECISIONS.md](docs/DECISIONS.md).

**Status:** phase 1 (accounts, products and sales). The backend API works; its screens come in later phases.

## Run everything

You need Docker with Compose. Ports 5173, 8080 and 5432 must be free.

The first time, create your settings file:

```bash
cp .env.example .env
```

In `.env`, set `JWT_SECRET` (create one with `openssl rand -hex 32`), `ADMIN_EMAIL` and `ADMIN_PASSWORD`. Then start everything:

```bash
docker compose up --build
```

| What | Address |
| --- | --- |
| Page | http://localhost:5173 |
| Health, including the database | http://localhost:8080/actuator/health |
| PostgreSQL | localhost:5432, database, user and password all `flashsale` |

Use `localhost`, not `127.0.0.1`: the backend accepts browser calls only from `FRONTEND_ORIGIN`.

Press Ctrl+C to stop. `docker compose down` removes the containers and keeps the data. Adding `-v` **deletes the database** too.

## Change a setting

Edit `.env`, then start again with `--build`. Each setting is explained in [.env.example](.env.example). Git ignores `.env`.

## Try the API

```bash
# Log in as the admin from your .env
curl -s localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"YOUR_ADMIN_EMAIL","password":"YOUR_ADMIN_PASSWORD"}'

# Use the token from the answer
curl -s localhost:8080/api/admin/sales -H 'Authorization: Bearer PASTE_THE_TOKEN'

# Public, no login needed
curl -s localhost:8080/api/sales
```

## Test the backend

You need a JDK (21 or newer) and Docker running. The tests start their own temporary PostgreSQL.

```bash
cd backend
./mvnw test
```

## Develop without rebuilding images

You also need Node.js 22.12 or newer. Run each part in its own terminal:

```bash
docker compose up db
cd backend && set -a && . ../.env && set +a && ./mvnw spring-boot:run
cd frontend && npm install && npm run dev
```

The backend doesn't read `.env` by itself, so the second line loads it first.

## Folders

- `backend/`: Spring Boot application
- `frontend/`: React application
- `load/`: k6 load tests, from phase 2
- `docs/`: specification and decisions
