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

### WSL setup and port conflicts

Run `java -version` and `mvn -version` inside WSL before starting the API. On Ubuntu or Debian with Java 21 available in the package repositories, install both tools with `sudo apt update && sudo apt install openjdk-21-jdk maven`.

If Docker reports that port `5432` is in use, choose a free host port in the same WSL shell where you will start the API.

```bash
export SENTINEL_POSTGRES_PORT=55432
docker compose -f infra/compose.yaml up -d --wait
export SENTINEL_JDBC_URL="jdbc:postgresql://127.0.0.1:${SENTINEL_POSTGRES_PORT}/sentinel"
```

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

This slice verifies installation ownership and syncs repository metadata. Dashboard sign-in and automatic grant reconciliation are separate work.

## Workflow ingestion worker

Generate a private key for the same GitHub App. Store it outside the repository. If GitHub provides a PKCS#1 key, convert it to an unencrypted PKCS#8 PEM using OpenSSL and restrict local access to both files.

```powershell
openssl pkcs8 -topk8 -nocrypt -in github-app.pem -out github-app-pkcs8.pem
$env:SENTINEL_GITHUB_WORKER_ENABLED = 'true'
$env:SENTINEL_GITHUB_PRIVATE_KEY_FILE = '<absolute path to github-app-pkcs8.pem>'
```

Start the API with the existing database and GitHub App environment. The worker consumes verified completed-run deliveries, uses a repository-scoped installation token with Actions read, and imports the exact run attempt, jobs and steps. Trigger a run on the connected test repository and inspect `workflow_run_attempt`, `workflow_run_job` and `workflow_run_step`. Rerun the same workflow and check that both attempt numbers are present.

The queue lives in `github_workflow_ingestion_job`. Its state and failure code show whether a delivery was imported, is waiting to retry, or exhausted retries. Rate-limit responses temporarily pause new claims for the installation. This worker consumes incoming events. Historical backfill and automatic recovery for deliveries GitHub never delivered remain separate work.

## Read workflow history

Start Next.js with the API origin matching your running Sentinel backend. For example, in WSL with the backend on port 8081:

```bash
SENTINEL_API_ORIGIN=http://localhost:8081 npm --prefix frontend run dev
```

Use `http://localhost:3000` in the same browser that completed onboarding. The dashboard lists your connected repositories and lets you expand each attempt to see its jobs. Keep the browser hostname consistent across the dashboard and OAuth callback so the session cookie is available to both. The proxy defaults to `http://localhost:8080` when the variable is unset.

Complete GitHub onboarding in your browser to start a Sentinel session. The callback returns `organizationId` and a `repositories` array with each repository's Sentinel `id`. In the same browser session, open `http://localhost:8080/api/v1/orgs/<organizationId>/repos/<repositoryId>/runs`. The endpoint returns the latest 20 attempts by default. Use `?limit=1` through `?limit=50` to change that window.

Reruns share a `githubRunId` and have distinct `attempt` values. Job `durationMs` is null when timestamps are missing or reversed. An accessible repository with no imported runs returns an empty array.

### Critical path

For newly ingested push and manually dispatched runs, Sentinel can read a same-repository workflow file at the run's commit using Contents read. It matches static job names and weighs declared `needs` dependencies with observed job durations. The dashboard shows the longest dependency chain and its modeled minimum, excluding queueing and other gaps. Older attempts and runs with unverifiable source, matrix jobs, reusable workflows, or incomplete timings show an unavailable result.

Successful attempts with a timed critical path can include a `profile_critical_path_job` recommendation. It identifies the longest job on that path and reports the observed job time and modeled path duration. The recommendation uses one attempt as evidence and asks for comparisons across similar successful runs before making changes.

New attempts with a verified workflow revision also show workflow security checks. Sentinel flags explicit `write-all` permissions and external actions or reusable workflows without a full commit pin. Container actions are checked for a SHA-256 digest. Older attempts and unavailable workflow definitions show an unavailable audit.

### Offline npm dependency scan (WSL)

The worker can scan a root `package-lock.json` at the attempt's exact commit. It needs Docker on the same host and GitHub Contents read. To enable it, pull an approved OSV-Scanner v2 release, select its repository digest, and preload the npm advisory snapshot:

```bash
read -rp 'Approved OSV-Scanner v2 tag: ' osv_version
osv_tag="ghcr.io/google/osv-scanner:$osv_version"
docker pull "$osv_tag"
export SENTINEL_OSV_IMAGE="$(docker image inspect --format '{{index .RepoDigests 0}}' "$osv_tag")"
export SENTINEL_OSV_CACHE_DIRECTORY="$HOME/.cache/sentinel-osv"
mkdir -p "$SENTINEL_OSV_CACHE_DIRECTORY/osv-scalibr/npm"
curl -fL https://osv-vulnerabilities.storage.googleapis.com/npm/all.zip \
  -o "$SENTINEL_OSV_CACHE_DIRECTORY/osv-scalibr/npm/all.zip"
chmod a+r "$SENTINEL_OSV_CACHE_DIRECTORY/osv-scalibr/npm/all.zip"
```

Restart the worker in that terminal. Trigger a new run in an installed repository with a root npm lockfile. The attempt displays known findings from the local snapshot, its advisory fix versions, or the reason the scan was incomplete. Refresh the snapshot out of band. The container uses the lockfile and npm advisory archive as read-only mounts and runs offline. This opt-in adapter requires a trusted, locally available Docker daemon.

The repository dashboard tracks findings from new default-branch push scans, separately for each workflow. A finding is identified by advisory, npm package and installed version. Complete scans can open, resolve or reopen a finding. Partial and unavailable scans leave findings as they were. Late deliveries from older runs cannot overwrite newer observations. This view is also available at `GET /api/v1/orgs/<orgId>/repos/<repoId>/findings` to authorized workspace members. Historical attempts retain their own scan result.
