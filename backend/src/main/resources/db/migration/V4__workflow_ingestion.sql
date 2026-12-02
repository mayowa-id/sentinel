alter table github_workflow_ingestion_job
    add column state text not null default 'pending'
        check (state in ('pending', 'running', 'completed', 'failed')),
    add column attempts integer not null default 0 check (attempts >= 0),
    add column lease_id uuid,
    add column leased_until timestamptz,
    add column failure_code text,
    add constraint github_ingestion_lease_consistency check (
        (state = 'running' and lease_id is not null and leased_until is not null)
        or (state <> 'running' and lease_id is null and leased_until is null)
    );

drop index github_workflow_ingestion_job_available_idx;
create index github_ingestion_pending_idx
    on github_workflow_ingestion_job (available_at, delivery_id) where state = 'pending';
create index github_ingestion_expired_idx
    on github_workflow_ingestion_job (leased_until, delivery_id) where state = 'running';

create table github_ingestion_rate_limit (
    github_installation_id bigint primary key,
    resume_at timestamptz not null
);

create table workflow_run_attempt (
    id uuid primary key,
    repository_id uuid not null references repository (id),
    github_run_id bigint not null,
    attempt integer not null check (attempt > 0),
    github_workflow_id bigint not null,
    head_sha text not null,
    event text not null,
    status text not null,
    conclusion text,
    started_at timestamptz,
    unique (repository_id, github_run_id, attempt)
);

create table workflow_run_job (
    id uuid primary key,
    attempt_id uuid not null references workflow_run_attempt (id),
    github_job_id bigint not null,
    name text not null,
    status text not null,
    conclusion text,
    started_at timestamptz,
    completed_at timestamptz,
    unique (attempt_id, github_job_id)
);

create table workflow_run_step (
    job_id uuid not null references workflow_run_job (id) on delete cascade,
    step_number integer not null check (step_number > 0),
    name text not null,
    status text not null,
    conclusion text,
    started_at timestamptz,
    completed_at timestamptz,
    primary key (job_id, step_number)
);
