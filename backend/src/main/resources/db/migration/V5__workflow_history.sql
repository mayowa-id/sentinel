create index workflow_run_attempt_recent_idx
    on workflow_run_attempt (repository_id, started_at desc nulls last, id desc);
