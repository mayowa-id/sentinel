create table dependency_scan_scope (
    id uuid primary key,
    repository_id uuid not null references repository (id),
    github_workflow_id bigint not null,
    branch text not null,
    latest_run_created_at timestamptz not null,
    latest_run_id bigint not null,
    latest_run_attempt integer not null check (latest_run_attempt > 0),
    unique (repository_id, github_workflow_id, branch)
);

create table dependency_finding (
    scope_id uuid not null references dependency_scan_scope (id),
    package_name text not null,
    package_version text not null,
    advisory_id text not null,
    opened_attempt_id uuid not null references workflow_run_attempt (id),
    last_seen_attempt_id uuid not null references workflow_run_attempt (id),
    resolved_attempt_id uuid references workflow_run_attempt (id),
    primary key (scope_id, package_name, package_version, advisory_id)
);
