create table repository_security_policy (
    repository_id uuid primary key references repository (id),
    require_workflow_audit boolean not null default true,
    require_dependency_scan boolean not null default true,
    fail_on_workflow_findings boolean not null default true,
    fail_on_dependency_findings boolean not null default true,
    updated_at timestamptz not null default now()
);
