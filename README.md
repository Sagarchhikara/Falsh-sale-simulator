# Flash sale

A Java and React service that sells 100 units to 10,000 buyers and never sells one twice.
The full design is in [docs/SPEC.md](docs/SPEC.md), and choices made along the way are in [docs/DECISIONS.md](docs/DECISIONS.md).

**Status:** phase 0 (setup). There are no features yet.

## Run everything

You need Docker with Compose. Ports 5173, 8080 and 5432 must be free.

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

```bash
cp .env.example .env
```

Edit `.env`, then start again with `--build`. Each setting is explained in [.env.example](.env.example). Git ignores `.env`.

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
cd backend && ./mvnw spring-boot:run
cd frontend && npm install && npm run dev
```

The backend doesn't read `.env` when run this way. It uses the local defaults in `application.yml`, or variables you export.

## Folders

- `backend/`: Spring Boot application
- `frontend/`: React application
- `load/`: k6 load tests, from phase 2
- `docs/`: specification and decisions
