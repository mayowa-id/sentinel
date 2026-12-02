# Local development

Install Java 21, Maven 3.9, Node.js 22 with npm, and Docker with Compose.

From the repository root in PowerShell, start PostgreSQL.

```powershell
docker compose -f infra/compose.yaml up -d --wait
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

Spring Boot applies Flyway migrations from `backend/src/main/resources/db/migration` before starting the API or its integration tests. JDBC handles application queries. The local credentials above are for the Compose database.

### Existing foundation database

For a database already initialized by the published MikroORM foundation, back it up and verify that its schema matches `V1__foundation.sql` and has no later schema changes. To record that existing schema as Flyway version 1 and apply subsequent migrations on the next API start, set `SPRING_FLYWAY_BASELINE_ON_MIGRATE=true` and `SPRING_FLYWAY_BASELINE_VERSION=1` for that start only. Remove both settings afterward. Fresh databases need neither setting.

## GitHub webhook intake

Set `SENTINEL_GITHUB_WEBHOOK_SECRET` in the API environment to the same secret configured for the GitHub App. Without it, the endpoint returns 503. Configure GitHub to send JSON to `POST /api/v1/webhooks/github` over HTTPS and subscribe to workflow run events. Requests are limited to 1 MiB.

A verified completed workflow run stores a minimal delivery record and a pending ingestion job in one transaction. Replaying the delivery ID leaves one job. The backend integration tests use a fixture secret and PostgreSQL. Workflow job consumption is a subsequent slice.

## GitHub App onboarding

Register a private GitHub App and install it on a test account. Leave **Request user authorization (OAuth) during installation** off for this manual onboarding flow. Grant read access to Actions, Contents and Pull requests. Metadata read is included by GitHub. For organization installations also grant Members read so Sentinel can verify the owner's role. Set an authorization callback URL such as `http://localhost:8080/api/v1/github/callback`, then pass the matching URL, the App client ID, and its client secret to the API.

```powershell
$env:SENTINEL_GITHUB_CALLBACK_URL = 'http://localhost:8080/api/v1/github/callback'
$env:SENTINEL_GITHUB_CLIENT_ID = '<GitHub App client ID>'
# Supply SENTINEL_GITHUB_CLIENT_SECRET through your local secret environment.
```

Start the API and open `http://localhost:8080/api/v1/github/onboarding?installationId=<installation-id>` in a browser. Use the installation ID from the App installation settings. After GitHub authorization the callback returns the Sentinel workspace ID and synced repository count. Repeat the flow to refresh granted repositories. The OAuth challenge lives in the API session for ten minutes and the access token is used only during the callback. For HTTPS set `SENTINEL_SESSION_COOKIE_SECURE=true`.

This slice verifies installation ownership and syncs repository metadata. Dashboard sign-in, automatic grant reconciliation and workflow history ingestion are separate work.
