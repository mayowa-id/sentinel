create table compliance_alert (
    id uuid primary key,
    organization_id uuid not null references organization (id),
    repository_id uuid not null references repository (id),
    attempt_id uuid not null unique references workflow_run_attempt (id),
    status text not null check (status in ('fail', 'incomplete')),
    created_at timestamptz not null default now(),
    acknowledged_at timestamptz
);
