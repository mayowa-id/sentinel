create table github_webhook_delivery (
    delivery_id uuid primary key,
    github_installation_id bigint not null,
    github_repository_id bigint not null,
    github_run_id bigint not null,
    run_attempt integer not null check (run_attempt > 0),
    received_at timestamptz not null default now()
);

create table github_workflow_ingestion_job (
    delivery_id uuid primary key references github_webhook_delivery (delivery_id),
    available_at timestamptz not null default now()
);

create index github_workflow_ingestion_job_available_idx
    on github_workflow_ingestion_job (available_at, delivery_id);
