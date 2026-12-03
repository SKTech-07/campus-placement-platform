# Campus Placement Platform

A single-college placement system for students, recruiters, and placement administrators. Project documentation v1.2 defines the implementation baseline.

## Run locally

Use Java 21, Node.js 24.22.2, and Docker Compose. From the project root, set MYSQL_PASSWORD and MYSQL_ROOT_PASSWORD in your shell, then start the database.

```sh
docker compose up -d mysql
```

Once MySQL accepts connections, launch the API from the same shell.

```sh
cd backend
./mvnw spring-boot:run
```

The API health endpoint is available at http://localhost:8080/actuator/health. Flyway applies the migrations at startup. In a second terminal start the frontend.

```sh
cd frontend
npm ci
npm run dev
```

## Phase 0

The initial scaffold includes the frontend placeholder, backend startup, build workflows, the department table, and the editable ER diagram in docs/. The remaining schema, constraint tests, and college department seed belong to this phase. Section 1.3 of v1.2 supplies the provisional policy defaults.
