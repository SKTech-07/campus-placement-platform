# Campus Placement Platform

A placement system for a single college. The Spring Boot backend supports authentication, departments and profiles, company approvals, recruitment drives, job management, and eligibility previews. The React frontend is a placeholder. Project documentation v1.2 defines the schema. See [the editable ER diagram](docs/er-diagram.mmd).

## Prerequisites

Use Java 21, Node.js 24.22.2 with npm, and Docker with Compose v2 or newer. The Maven Wrapper is in `backend/`. For a native database, use MySQL 8.4. The backend listens on port 8080 and expects MySQL on localhost port 3306.

## Start MySQL

Choose one setup. Start instructions assume your shell is in the project root.

**Existing native installation.** Start your local MySQL service. The configured SKCET installation already has a `placement` database, a local `placement` account with privileges on that database, and the account password in a private root-level `.env` file. Use the private launcher described under “Authentication and local administrator setup” to start the backend.

**Fresh Compose installation.** Make sure port 3306 is free and supply the dedicated `MYSQL_PASSWORD` and `MYSQL_ROOT_PASSWORD` using your local secret configuration. Compose reads the project-root `.env` by default. MySQL uses the initialization variables only when the data volume is empty.

```sh
docker compose up -d --wait mysql
```

Compose creates the database and the application account on first startup. The backend uses only `MYSQL_PASSWORD`. Keep credentials out of Git. Use `docker compose stop mysql` to stop the database while retaining its volume. Homebrew installations that expose a standalone Compose binary can use `docker-compose` for the same commands.

## Start the backend and verify the database

```sh
cd backend
./mvnw spring-boot:run
```

Open [backend health](http://localhost:8080/actuator/health). Flyway applies pending migrations before JPA starts. V1 creates departments, V2 inserts nine SKCET departments, V3 adds accounts and profiles, V4 adds drives, jobs and resumes, and V5 adds applications, history, interviews and notifications. V6 enforces exact uppercase user role names. Existing rows must already use STUDENT, RECRUITER, or ADMIN for V6 to succeed. Keep applied migrations immutable. Use the next version for later changes.

Hibernate uses `ddl-auto=validate`. Hibernate checks the Phase 1 entity mappings on startup. The integration tests check the physical schema, relationships, and constraints directly in MySQL. Cross-row rules such as the five-resume limit require later transactional service code.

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

## Authentication and local administrator setup

The private macOS launcher installed for this workspace is outside Git. Run it from Terminal:

```sh
"$HOME/.local/share/campus-placement/start-backend"
```

It reads the existing application database password, verifies the native MySQL listener, retrieves the signing key from macOS Keychain, and prompts privately for `ADMIN_EMAIL` and `ADMIN_PASSWORD`. Other installations must supply `JWT_SECRET` as standard Base64 representing at least 32 random bytes. Use a dedicated administrator email and an initial password of 8–72 UTF-8 bytes with an uppercase letter, lowercase letter and digit. Keep administrator and database passwords distinct. The launcher starts the Maven Wrapper in a child process of Terminal. Press Control-C to stop Maven and Spring Boot and release their environment. The launcher does not export values into the calling shell.

The backend creates a bootstrap administrator only if no administrator exists. After initial login, use `POST /api/auth/change-password` before accessing administrative routes. Existing administrators retain their credentials. Access tokens belong in browser memory. Use `APP_ALLOWED_ORIGINS` for a comma-separated list of exact browser origins. Refresh and logout require JSON content and a matching Origin header. In production use the `prod` profile for Secure cookies. Swagger UI is at `/swagger-ui/index.html` and the generated specification is at `/v3/api-docs`.


## Backend Core API

Open Swagger UI, sign in through `POST /api/auth/login`, and use **Authorize** with the returned access token. To exercise the first-admin flow, sign in with the bootstrap account and call `POST /api/auth/change-password`. Student and recruiter registrations have separate public endpoints.

| Role | API areas |
| --- | --- |
| Public | Active departments, registration and login |
| Student | Own profile, active drives, open jobs and eligibility reasons |
| Recruiter | Own company, active drives, draft jobs, publication and closure |
| Administrator | Departments, academic verification, company reviews and drives |

Company approval is required to publish a job. In Swagger UI, use an approved recruiter to publish a draft, then authorize as a student and request `GET /api/students/jobs/{id}/eligibility`. Each failed criterion appears in `reasons`. Set `eligibleOnly=true` on the student job list to apply the same rules.

The default backend verification command is `(cd backend && ./mvnw verify)`. It exercises the schema upgrade path and role-specific HTTP flows against separate MySQL 8.4.13 test databases.
