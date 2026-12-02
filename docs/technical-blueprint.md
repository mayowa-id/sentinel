# Sentinel CI technical blueprint

## 1. Product boundary

Sentinel CI helps teams ship faster and safer on GitHub Actions. The first customer is a small or midsize team running JavaScript or TypeScript workflows. One repository should be able to connect the App, see where CI time goes, find workflow and dependency risks, review a policy-checked recommendation, and measure the result after applying it.

The MVP advises and optionally publishes GitHub Checks. Existing workflows continue executing. Customers apply approved changes through their normal review process. The MVP includes historical run analytics, critical-path modeling, explainable recommendations, workflow auditing, OSV lockfile scanning, policy evaluation, and observed baseline comparisons. Follow-up releases add test telemetry, duration-aware sharding, shadow-mode impact analysis, toolchain compatibility benchmarking, secret scanning, SBOM and container analysis, and explicitly approved PR automation. Community distribution, hosted onboarding, billing, and enterprise governance follow evidence from the core product. Share deterministic analysis code between hosted and future community entry points.

## 2. Architecture

```mermaid
flowchart LR
    Engineer["Engineer or organization admin"] --> Dashboard["Sentinel dashboard"]
    Engineer --> GitHub["GitHub repositories, PRs and Actions"]
    Dashboard --> Control["Sentinel control plane"]
    GitHub -->|Signed webhook| Control
    Control -->|Scoped API calls and optional Checks| GitHub
    Control --> DB[("PostgreSQL")]
    Control -->|Immutable analysis inputs| Scanner["Isolated scanner"]
    Scanner -->|Validated findings| Control
```

```mermaid
flowchart TB
    Browser --> Next["Next.js dashboard"]
    Next --> API["Spring MVC API and Spring Security"]
    GitHub --> Ingress["Signed webhook ingress"]
    API --> Domain["Identity, repositories, policies and reporting"]
    Ingress --> DB[("PostgreSQL inbox, jobs and domain data")]
    Domain --> DB
    DB <--> Worker["Spring worker profile"]
    Worker --> Adapter["GitHub API adapter"]
    Worker --> Analytics["Workflow analytics and optimization"]
    Worker --> Security["Workflow audit and scanner adapter"]
    Security --> Sandbox["Isolated scanner runtime"]
    Analytics --> Planner["Execution planner"]
    Security --> Planner
    Planner --> Publisher["Check observation and publication"]
    Publisher --> Adapter
```

Use a Java 21 Spring Boot modular monolith with Maven Wrapper, Spring MVC, Spring Security, Actuator, explicit SQL via Spring JDBC, PostgreSQL and Flyway. The HTTP API and background worker are profiles of the same artifact. A PostgreSQL-backed durable queue gives atomic receipt and enqueue, and avoids a second durability system at launch. Add Redis for demonstrated cache or coordination needs. Use Next.js App Router with TypeScript, a locked npm dependency tree, and typed contracts. Patch versions and runtime images are pinned during foundation verification. [Spring Boot compatibility](https://docs.spring.io/spring-boot/3.5/system-requirements.html) · [Next.js runtime requirements](https://nextjs.org/docs/app/getting-started/installation)

| Path | Ownership |
| --- | --- |
| `backend/` | Maven wrapper, Java application, migrations in `src/main/resources/db/migration`, unit and integration tests |
| `frontend/` | `src/app` routes, feature components, typed API client and frontend tests |
| `infra/` | Docker Compose, container definitions and deployment templates as needed |
| `docs/` | Blueprint, API contract, dev setup, benchmark methodology and operational runbooks |
| `fixtures/` | Synthetic workflows, sanitized GitHub responses, scanner fixtures and benchmark inputs |
| `.github/workflows/` | Sentinel’s own CI, added with the foundation checks |

Use feature packages under `com.sentinelci`. Within each, keep DTOs, application services and persistence local. Cross-module calls use the owning module’s public service or event, and only the owning module writes its records.

| Module | Responsibility |
| --- | --- |
| Identity | GitHub sign-in, browser sessions, organizations, membership, role checks |
| GitHub integration | Installation lifecycle, tokens, signatures, pagination, rate limits and reconciliation |
| Repositories | Tenant ownership, enabled repositories, sync state and immutable commit inputs |
| Workflow analytics | Attempts, jobs, steps, historical metrics and comparisons |
| Optimization | Workflow parsing, DAG modeling, critical paths and evidence for candidate changes |
| Test intelligence | Test observations, historical estimates, shard plans and shadow outcomes after MVP |
| Dependency analysis | JS/TS package and import graph snapshots and explanation paths after MVP |
| Security | Workflow rules, scanner requests, result normalization and finding lifecycle |
| Policy | Versioned rules, mandatory obligations and evaluation reasons |
| Planning | Reproducible candidate plans and policy outcomes |
| Recommendations | Review decisions, implementation evidence and baseline attribution |
| Notifications and audit | Check publication, transition history and operator diagnostics |

Browser traffic uses a single origin with a routing proxy. Spring owns the session and applies secure, HttpOnly cookies and CSRF protection to browser mutations. The webhook is independently signature-authenticated. OAuth maps immutable GitHub user IDs to users. Owners manage tenant settings and installation claims, maintainers review recommendations and manage repository settings, and viewers read permitted data. Every repository query is scoped to an authorized organization. Workers derive tenant context from the installation and repository mapping and recheck it before persistence and publication. Tenant-qualified foreign keys enforce repository ownership. Keep App keys and webhook secrets in a secrets manager for deployed environments.

## 3. Persistence

```mermaid
erDiagram
    USER_ACCOUNT ||--o{ MEMBERSHIP : holds
    ORGANIZATION ||--o{ MEMBERSHIP : grants
    ORGANIZATION ||--o{ INSTALLATION : owns
    INSTALLATION ||--o{ REPOSITORY : authorizes
    REPOSITORY ||--o{ WORKFLOW : contains
    WORKFLOW ||--o{ WORKFLOW_REVISION : versions
    WORKFLOW ||--o{ WORKFLOW_ATTEMPT : executes
    WORKFLOW_ATTEMPT ||--o{ WORKFLOW_JOB : contains
    WORKFLOW_JOB ||--o{ WORKFLOW_STEP : contains
    REPOSITORY ||--o{ SECURITY_SCAN : receives
    REPOSITORY ||--o{ SECURITY_FINDING : tracks
    SECURITY_SCAN ||--o{ FINDING_OBSERVATION : emits
    SECURITY_FINDING ||--o{ FINDING_OBSERVATION : records
    ORGANIZATION ||--o{ POLICY_VERSION : defines
    REPOSITORY ||--o{ EXECUTION_PLAN : proposes
    EXECUTION_PLAN ||--o{ PLAN_JOB : contains
    EXECUTION_PLAN ||--o{ POLICY_EVALUATION : receives
    POLICY_VERSION ||--o{ POLICY_EVALUATION : governs
    REPOSITORY ||--o{ RECOMMENDATION : receives
    RECOMMENDATION ||--o{ RECOMMENDATION_DECISION : records
    RECOMMENDATION ||--o{ MEASUREMENT : compares
    ORGANIZATION ||--o{ AUDIT_EVENT : records
    WEBHOOK_DELIVERY ||--o{ BACKGROUND_JOB : schedules
```

Use internal UUIDs and separate provider IDs. Add tenant-qualified relationships from repository-owned children to their parents. GitHub installation IDs have one active tenant binding, repository IDs are unique within an installation, and workflow execution is unique by repository, GitHub run ID and attempt number. Jobs are unique per attempt by remote job ID and steps per job by step number. A workflow revision records its source commit, path, digest and parse status. An attempt may have an unresolved revision and must expose that gap. Store timestamps in UTC and durations in milliseconds. Index tenant and repository history by descending execution time, and runnable background work by state and eligibility time.

Security findings have a stable fingerprint based on repository, scanner/rule and logical location or dependency identity. Versioned observations record evidence status, severity, confidence and source location. Resolve only after a successful comparable scan covers the same scope. Plans record base and head SHA, input digests, rule and model versions, evidence references and decision reasons. Measurements record compared run IDs, cohort filters, sample counts and data coverage. Add test sessions, observations, graph snapshots and shard manifests when instrumentation starts.

## 4. GitHub integration and work dispatch

- Begin with repository Metadata read, Actions read, Contents read and Pull requests read. Subscribe to installation, installation repositories, completed workflow runs and relevant pull request lifecycle events. Add Checks write when publishing is available and let each repository opt in. The analysis path needs no repository-content write grant. [GitHub App registration](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app) · [Workflow jobs](https://docs.github.com/en/rest/actions/workflow-jobs) · [Check runs](https://docs.github.com/en/rest/checks/runs)
- Use an App JWT for installation-level authentication and short-lived installation tokens for repository API operations. Scope tokens to repository and capability where practical. Keep token material out of logs, storage and browser responses. Bind installs only after validating the signed-in user's access to the installation and authority to manage the Sentinel organization. Treat callback parameters as untrusted and use a single-use state bound to the user and tenant. [Setup URL verification](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/about-the-setup-url) · [Installation tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app)

```mermaid
sequenceDiagram
    actor Admin
    participant UI as Sentinel dashboard
    participant API as Sentinel API
    participant GH as GitHub
    participant W as Worker
    Admin->>UI: Sign in and select organization
    UI->>API: Start installation
    API-->>Admin: Redirect with onboarding state
    Admin->>GH: Install App and grant repository access
    GH-->>API: Installation event or callback details
    API->>GH: Verify user installation access
    API->>API: Verify tenant authority and bind installation
    API-->>W: Schedule repository sync and initial backfill
    W->>GH: List authorized repositories and fetch recent runs
    UI->>API: Poll connection and progress
    API-->>UI: Show results or actionable sync state
```

```mermaid
sequenceDiagram
    participant GH as GitHub
    participant API as Webhook receiver
    participant DB as PostgreSQL
    participant W as Worker
    GH->>API: Signed workflow_run.completed
    API->>API: Verify raw bytes and validate event envelope
    API->>DB: Insert delivery and enqueue atomically
    API-->>GH: Acknowledge after commit
    W->>DB: Claim work with a lease
    W->>GH: Fetch attempt, paginated jobs and revision evidence
    W->>DB: Upsert attempt and schedule analysis
    W->>DB: Release lease and record outcome
```

Validate HMAC SHA-256 in constant time over the raw request before interpreting the payload. Limit request size and store a typed envelope with a unique delivery ID. Worker claims use transactionally assigned lease tokens with expiry, bounded retries and a terminal failure state. Guard final writes against stale leases and use idempotency keys for durable side effects. Deduplicate independently by delivery and business identity. A retry after an external Check creation timeout reconciles remote Check identity before retrying and records any unresolved publish result. Backfill incrementally with cursors and an overlap window. Respect rate-limit and retry headers, pause per installation, and reconcile missed events using periodic repository sync and run backfill. Support approved operational replay because GitHub does not automatically redeliver failed deliveries. Revoked access disables new reads and publication and is reflected in the dashboard. [Signature verification](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries) · [Failed deliveries](https://docs.github.com/en/webhooks/using-webhooks/handling-failed-webhook-deliveries) · [Rate limits](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api)

## 5. Measurement and optimization

| Capability | Data and feasibility |
| --- | --- |
| Run analytics | Fetch attempt-specific jobs and step timings. Derive elapsed time from a documented attempt start/end boundary and observed runner time from the sum of timed executed jobs. For queue metrics use an attributable queued timestamp collected from supported events. Missing timing yields unavailable metrics or explicit partial coverage. [Workflow jobs](https://docs.github.com/en/rest/actions/workflow-jobs) · [Workflow runs](https://docs.github.com/en/rest/actions/workflow-runs) |
| Billing | Treat observed runner time as a compute proxy. Require billing evidence for observed spend and a versioned rate model for cost estimates. Model runner classes, rounding and usage assumptions explicitly. [GitHub job execution and billing](https://docs.github.com/en/actions/how-tos/monitor-workflows/view-job-execution-time) |
| Critical path | Parse commit-specific YAML with bounded parsing and extract job IDs and `needs`. Validate edge references and cycles. Use topological order and dynamic programming in O(V+E) with observed median job duration for comparable attempts. Return modeled lower bound, predecessor path, sample size and exclusions. |
| Parallelism | Preserve declared dependencies by default. A candidate edge change requires affirmative evidence about outputs, artifacts, conditions and deployment or security constraints, plus explicit review. Mark matrix attribution, reusable workflows, expressions or unknown runtime dependencies as incomplete when they cannot be resolved safely. |
| Caching and repeated setup | Use repeated step timing and versioned configuration as supporting evidence. Cache hit rates require explicit emitted telemetry or supported data. Propose compatibility checks before any tooling substitution. |
| Test sharding | Import structured JUnit-compatible results with stable suite/test identity, shard ID, duration, retries and outcome. Use duration percentiles or robust historical estimates, with a documented fallback for unseen tests. Apply longest processing time first using a minimum-load heap per compatible runner group. Keep exactly one assignment per schedulable test and preserve serial groups. Compare predicted makespan, actual makespan and runner time. |
| Test impact | Build versioned TypeScript import and monorepo package graphs, optionally enriched by coverage. Traverse reverse dependencies from changed nodes with explanation paths. Sensitive files, incomplete diffs or unresolved edges expand selection or trigger full suites. Shadow mode counts excluded failures under full execution and retains merge and release regression gates. |

```mermaid
flowchart LR
    Lint --> Verify["Required validation"]
    Build --> Tests
    Tests --> Verify
    Scan["Security scan"] --> Verify
    Verify --> Deploy
```

```mermaid
flowchart LR
    Payment["Changed payment module"] --> PaymentTest["Payment test"]
    Payment --> Wallet["Dependent wallet module"]
    Wallet --> WalletTest["Wallet test"]
    User["Independent user module"] --> UserTest["User test"]
```

The impact diagram follows reverse dependency edges from the changed module. For recommendation verification, capture explicit before and after cohorts by workflow, event, branch class, runner class, revision and outcome policy. Record adoption evidence, exclusions, sample size, median and tail duration, runner time and failure rates. Surface material cohort differences and insufficient evidence. Keep modeled gains separate from observed deltas and report security coverage against versioned obligations.

## 6. Security and policy

Start with bounded, static workflow checks for permissions, dependency pinning, untrusted input handling and other verifiable configuration risks. Use a common scanner adapter taking a tenant-owned repository reference, immutable commit, bounded input manifest, rule version and deadline. Return structured status, coverage, timestamps, engine version, and normalized findings or typed failures. Use OSV-Scanner against supported JS/TS lockfiles. Keep success, partial coverage, runtime errors and unsupported input distinct. [OSV lockfile scanning](https://google.github.io/osv-scanner/usage/scan-source) · [Supported manifests](https://google.github.io/osv-scanner/supported-languages-and-lockfiles/)

An isolated runtime accepts allowlisted scanner images and bounded read-only inputs. Apply CPU, memory, process, storage and wall-time limits. Use default-deny egress with a controlled advisory-data path such as preloaded metadata. Workers running scanners have no GitHub credentials, production DB credentials or host mounts. Repository files are analyzed as data. Validate output against a closed schema and persist allowlisted fields only. Keep secret values and raw scanner output out of logs, reports, notifications and persistent storage. Clean up scratch inputs even after timeout. Check output includes redacted evidence, status and a detail link.

Start with deterministic, typed rules. Version organization rules and repository additions. Merge mandatory obligations additively, with baseline validation retained when evaluation is incomplete. Evaluate required job identity, transitive dependencies, evidence freshness and verified successful execution at the applicable commit. A recommendation can pass plan validation while its required checks are pending. Track plan validity separately from observed check outcomes. Unknown policy inputs produce an incomplete decision and retain the full baseline. Review approval records intent and identity. It cannot satisfy a missing mandatory obligation.

```mermaid
flowchart TD
    PR["PR event and exact revisions"] --> Inputs["Load diff, workflow, history and policy"]
    Inputs --> Optimize["Analyze conservative candidates"]
    Inputs --> Obligations["Determine mandatory validations"]
    Optimize --> Candidate["Build candidate plan"]
    Obligations --> Candidate
    Candidate --> Evaluate{"Constraints satisfied?"}
    Evaluate -->|Yes| Propose["Record proposed plan and evidence"]
    Evaluate -->|Violation| Reject["Record rejection and reasons"]
    Evaluate -->|Incomplete| Baseline["Retain baseline and record missing inputs"]
    Propose --> Report["Dashboard and optional GitHub Check"]
    Reject --> Report
    Baseline --> Report
```

## 7. MVP API

Use JSON under `/api/v1` with OpenAPI, opaque cursor pagination, ISO-8601 timestamps, and machine-readable problem responses. Use 401 for absent authentication and 404 when an inaccessible tenant object would otherwise be disclosed. Identify intentional retries on mutation requests and use optimistic version checks for concurrent decisions.

| Method and route | Contract |
| --- | --- |
| `GET /session` | User identity, organizations and roles |
| `POST /orgs/{orgId}/github/onboarding` | Create state and return installation or authorization URL |
| `GET /github/callback` | Complete state and installation verification, then redirect to onboarding status |
| `POST /webhooks/github` | Signed JSON receipt, 202 once durable and 2xx for recognized duplicate deliveries |
| `GET /orgs/{orgId}/repos` | Paginated accessible repositories with connection and sync status |
| `GET /orgs/{orgId}/overview` | Date range and repository filters yield elapsed time, runner usage, compliance and severity totals with coverage |
| `GET /orgs/{orgId}/repos/{repoId}/runs` | Date, workflow, status and cursor filters yield attempts and timestamp provenance |
| `GET /orgs/{orgId}/repos/{repoId}/runs/{attemptId}` | Jobs, steps, available graph, path, modeled durations and limitations |
| `GET /orgs/{orgId}/repos/{repoId}/findings` | Filter by severity, state or scanner. Return redacted finding details and scan coverage |
| `GET /orgs/{orgId}/repos/{repoId}/plans/{planId}` | Head SHA, obligations, candidate jobs, validation outcome and observation state |
| `GET /orgs/{orgId}/repos/{repoId}/recommendations` | Candidate summaries and review states |
| `GET /orgs/{orgId}/repos/{repoId}/recommendations/{id}` | Rationale, risks, predicted impact and measured cohorts |
| `POST /orgs/{orgId}/repos/{repoId}/recommendations/{id}/decisions` | Accept, dismiss, defer or investigate with expected version and optional reason |
| `GET /orgs/{orgId}/policies`, `POST /orgs/{orgId}/policies` | Read effective policy or append an authorized, validated policy version |
| `PATCH /orgs/{orgId}/repos/{repoId}/settings` | Update allowlisted repository settings including Check publication |

Register sign-in, sign-out and OAuth endpoints through Spring Security. Finalize exact schemas as each slice lands. Use stable status codes for pending, partial and degraded results. Model mandatory Check outcomes only from recorded evidence. GitHub Checks are tied to the evaluated SHA and links point to tenant-authorized detail. Verify fork behavior separately before advertising PR-level coverage. [Check run API](https://docs.github.com/en/rest/checks/runs)

## 8. Dashboard and operations

The onboarding route handles GitHub sign-in, workspace selection, repository grant, backfill progress and retry guidance. Overview offers repository and date filters, measured CI elapsed time, aggregate runner time, policy compliance and open findings, followed by trends and repository status. Repositories and Performance lead to run-attempt detail, job durations and before/after graph inspection with evidence. Security shows finding detail, severity and scan coverage. Recommendations show rationale, confidence, risk, decisions and adoption measurements. Policies shows effective mandatory rules and decision history. Settings manages repository access, Check publication and sync status. Use honest empty, partial and loading states throughout. Post-MVP pages add sharding distributions and impacted test paths.

Local development uses Docker Compose for PostgreSQL and optional containerized frontend and backend, Maven Wrapper for JVM builds, and locked npm scripts for development and CI. Seed sanitized fixture data after migrations. The local integration path uses a private test App and a reachable HTTPS webhook endpoint once the user supplies credentials. Deployed environments use a TLS edge, independently scalable API and worker processes, managed PostgreSQL with backups, a separate scanner boundary, migration-before-rollout, readiness checks and secret-managed configuration. Instrument HTTP latency, webhook acceptance and lag, queue depth/retries, GitHub rate pressure, DB performance, scan coverage, recommendation errors and analysis duration with structured redacted logging, Micrometer and OpenTelemetry. Avoid high-cardinality tenant/repository IDs in metrics.

## 9. Stages and verification

Each stage records the commands run, demo result and open blockers in its review. A stage passes once its gate is exercised. The user owns branches, commits, tags and pushes.

| Stage | Depends on | Deliverable and verification gate |
| --- | --- | --- |
| 0. Blueprint and layout | Product brief | Review MVP boundaries, eight diagrams, staged gates and initial directory layout. |
| 1. Foundation | 0 | Spring API health, Next.js shell, local PostgreSQL and Flyway, session and tenancy skeleton, formatting and CI. A clean clone starts locally, applies migrations, serves the health route and dashboard, passes build/lint/tests and rejects cross-tenant access in PostgreSQL integration tests. |
| 2. GitHub ingestion | 1 | Private test App onboarding, repository sync, signed durable events and attempt-specific history. Demonstrate one real repository connection, a run with jobs/steps, duplicate replay, invalid signature rejection, a rerun and retry recovery after a simulated rate limit. |
| 3. Performance and recommendations | 2 | Show history, measurable metrics, DAGs and at least one explainable advisory recommendation. Verify known critical paths, malformed or incomplete graph behavior, metric provenance and deterministic results on fixtures. |
| 4. Security analysis and policy | 2 | Static workflow rules, isolated OSV adapter, finding lifecycle and policy versions. Verify positive/negative fixtures, unsupported coverage, timeout handling, result redaction and mandatory policy inheritance. |
| 5. Unified planning and Checks | 3, 4 | Produce auditable plans, approval history, comparison cohorts and opt-in PR Check reporting. Verify a compliant proposal, a rejected proposal that removes a required check, an incomplete-evidence baseline, and Check update/retry against a test PR. |
| 6. MVP hardening and release | 5 | Verify recovery, tenant isolation, scanner containment, observability, clean install documentation and benchmark reproducibility. Demo the complete path from installation to measured outcomes. |
| 7. Test intelligence | 6 | Ingest real test reports, verify every test is assigned once in LPT sharding, benchmark on representative suites and compare estimates to actuals. Run JS/TS impact analysis in shadow mode and track excluded failures, fallback frequency and coverage. |
| 8. Expansion | 6, 7 for test-related features | Introduce additional scanners and compatibility benchmarking, opt-in automation, community distribution and hosted operations as separate verified releases. |

Use unit tests for DAGs, metrics, planner rules, scoring and fingerprints. Use contract fixtures for GitHub pagination, events, permissions and scanner versions. Use Testcontainers PostgreSQL for migration, lease recovery, uniqueness, authorization, and parallel processing. Use browser tests for onboarding and dashboard decisions. Exercise revocation, cross-tenant IDs, concurrent claims, stale heads, incomplete scans and malformed workflow input. Benchmarks use reproducible fixtures and representative permitted repositories, archived workflow revisions and documented cohorts. Keep measurement results separate from illustrative fixtures.

| Risk | Control and verification |
| --- | --- |
| GitHub limits and missed events | Paginated backfill, rate-aware retries and reconciliation. Exercise delayed deliveries and interrupted sync. |
| Incomplete metadata and YAML semantics | Expose provenance and partial modeling. Fixtures cover matrices, aliases, reusable workflows and conditional jobs. |
| False findings | Version rules, track confidence and coverage, and validate with known clean and flagged inputs. |
| Unsafe optimization or policy bypass | Default to original dependencies and baseline coverage. Test missing and stale inputs, required gates and tenant rule inheritance. |
| Scanner isolation and secret leakage | Verify runtime bounds and sanitization with inert canary fixtures and scanner failures. |
| Tenant leakage | Authorize every context, scope data access and check worker ownership. Test hostile IDs across two organizations. |
| Test selection errors | Shadow against full results and fall back for incomplete or sensitive changes. |
| Misleading performance or cost claims | Publish cohort sizes, runner class, provenance, modeled assumptions and actual observed coverage. |

## 10. MVP definition of done

- A user can sign in, install the App on a real test repository, see backfilled and new run attempts, and recover from supported transient failures.
- The dashboard distinguishes observed elapsed time, aggregate runner time, modeled lower bounds and cost estimates. Unsupported inputs and partial coverage are visible.
- A recommendation explains the evidence, preserves mandatory constraints and supports an auditable user decision. A real before/after comparison identifies measured results and available sample sizes.
- Workflow and dependency scans produce traceable, redacted findings. Isolated scanning, tenant authorization and durable processing are exercised by automated tests.
- The planner rejects policy violations and retains baseline checks when key evidence is missing. Opt-in GitHub Checks report the evaluated revision and accurately distinguish pending, incomplete and observed outcomes.
- A clean checkout has reproducible builds, documented local setup and deployment, tested migrations, usable operational signals and verified release gates. No measured performance claim is made before the benchmark produces it.
