# Local development

Install Java 21, Maven 3.9, Node.js 22 with npm, and Docker with Compose.

From the repository root in PowerShell, start PostgreSQL and apply the schema.

```powershell
docker compose -f infra/compose.yaml up -d --wait
$env:SENTINEL_DATABASE_URL = 'postgresql://sentinel:sentinel-local@127.0.0.1:5432/sentinel'
npm --prefix backend/migrations ci
npm --prefix backend/migrations run up
```

In the same shell, start the API.

```powershell
$env:SENTINEL_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5432/sentinel'
$env:SENTINEL_DB_USER = 'sentinel'
$env:SENTINEL_DB_PASSWORD = 'sentinel-local'
mvn -f backend/pom.xml spring-boot:run
```

In another shell, start the dashboard.

```powershell
npm --prefix frontend ci
npm --prefix frontend run dev
```

Open [dashboard](http://localhost:3000) and [API health](http://localhost:8080/actuator/health).

Run `mvn -f backend/pom.xml verify` with the same JDBC environment and migrated database. Run `npm --prefix frontend run lint` and `npm --prefix frontend run build` for frontend checks.

MikroORM owns schema changes in `backend/migrations/sql`. The Spring application accesses the database through JDBC. Apply migrations before starting the API or running backend tests. Run migrations from a single job per database. The local credentials above are for the Compose database.
