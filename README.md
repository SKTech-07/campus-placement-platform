# Campus Placement Platform

A placement system for a single college. Phase 0 provides a Spring Boot backend, a React placeholder, and a MySQL database. Project documentation v1.2 defines the schema. See [the editable ER diagram](docs/er-diagram.mmd).

## Prerequisites

Use Java 21, Node.js 24.22.2 with npm, and Docker with Compose v2 or newer. The Maven Wrapper is in `backend/`. For a native database, use MySQL 8.4. The backend listens on port 8080 and expects MySQL on localhost port 3306.

## Start MySQL

Choose one setup. Start instructions assume your shell is in the project root.

**Existing native installation.** Start your local MySQL service. The configured SKCET installation already has a `placement` database, a local `placement` account with privileges on that database, and the account password in a private root-level `.env` file. Load it in the shell that will launch Spring Boot.

```sh
set -a
. ./.env
set +a
```

**Fresh Compose installation.** Make sure port 3306 is free. Set two distinct local passwords in your shell. For a first run you can generate them with the commands below. Save them privately for subsequent runs. MySQL uses the initialization variables only when the data volume is empty.

```sh
export MYSQL_PASSWORD="$(openssl rand -hex 32)"
export MYSQL_ROOT_PASSWORD="$(openssl rand -hex 32)"
docker compose up -d --wait mysql
```

Compose creates the database and the application account on first startup. The backend uses only `MYSQL_PASSWORD`. Keep credentials out of Git. Use `docker compose stop mysql` to stop the database while retaining its volume. Homebrew installations that expose a standalone Compose binary can use `docker-compose` for the same commands.

## Start the backend and verify the database

```sh
cd backend
./mvnw spring-boot:run
```

Open [backend health](http://localhost:8080/actuator/health). Flyway applies pending migrations before JPA starts. V1 creates departments, V2 inserts nine SKCET departments, V3 adds accounts and profiles, V4 adds drives, jobs and resumes, and V5 adds applications, history, interviews and notifications. V6 enforces exact uppercase user role names. Existing rows must already use STUDENT, RECRUITER, or ADMIN for V6 to succeed. Keep applied migrations immutable. Use the next version for later changes.

Hibernate uses `ddl-auto=validate`. Phase 0 has no JPA entities yet. The integration tests check the physical schema, relationships, and constraints directly in MySQL. Cross-row rules such as the five-resume limit require later transactional service code.

For Compose, open a MySQL prompt from the root:

```sh
docker compose exec mysql mysql -uplacement -p placement
```

For native MySQL, use `mysql -h127.0.0.1 -uplacement -p placement`. Enter the application password and run:

```sql
SHOW TABLES;
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT id, code, name, active FROM departments ORDER BY id;
```

Expect 13 application tables plus Flyway history, six successful migrations, and nine active departments after initial setup.

## Run checks

Start a Docker-compatible engine. From the root run:

```sh
(cd backend && ./mvnw verify)
(cd frontend && npm ci && npm run build)
```

Backend tests use an isolated MySQL 8.4.13 Testcontainer. On Colima, set `DOCKER_HOST` to the Unix socket shown by your Colima context and `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock`. GitHub Actions also runs `bash infra/verify-compose.sh` on a clean runner. This smoke test needs a free port 3306 and creates a separately named Compose project and volume with generated passwords. On exit it removes its own containers, network, named MySQL volume, and temporary backend log directory.

## Start the frontend

In a separate terminal from the project root:

```sh
cd frontend
npm ci
npm run dev
```

Open the local address Vite prints.
