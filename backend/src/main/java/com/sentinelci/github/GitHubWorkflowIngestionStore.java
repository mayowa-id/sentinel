package com.sentinelci.github;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelci.analytics.PolicyEvaluation;
import com.sentinelci.analytics.RepositorySecurityPolicy;
import com.sentinelci.analytics.WorkflowAudit;
import com.sentinelci.analytics.DependencyScan;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class GitHubWorkflowIngestionStore {
    static final int MAX_ATTEMPTS = 6;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final DependencyFindingLifecycle findings;

    GitHubWorkflowIngestionStore(JdbcTemplate jdbc, ObjectMapper json, DependencyFindingLifecycle findings) {
        this.jdbc = jdbc;
        this.json = json;
        this.findings = findings;
    }

    @Transactional
    public Work claim() {
        jdbc.update("""
                update github_workflow_ingestion_job
                set state = 'failed', lease_id = null, leased_until = null, failure_code = 'lease_expired'
                where state = 'running' and leased_until <= now() and attempts >= ?
                """, MAX_ATTEMPTS);
        return jdbc.query("""
                with next_job as (
                    select j.delivery_id from github_workflow_ingestion_job j
                    join github_webhook_delivery d using (delivery_id)
                    left join github_ingestion_rate_limit throttle
                        on throttle.github_installation_id = d.github_installation_id
                    where ((j.state = 'pending' and j.available_at <= now())
                        or (j.state = 'running' and j.leased_until <= now()))
                      and j.attempts < ? and (throttle.resume_at is null or throttle.resume_at <= now())
                    order by j.available_at, j.delivery_id
                    limit 1 for update of j skip locked
                )
                update github_workflow_ingestion_job j
                set state = 'running', attempts = j.attempts + 1, lease_id = ?,
                    leased_until = now() + interval '5 minutes'
                from next_job n join github_webhook_delivery d on d.delivery_id = n.delivery_id
                where j.delivery_id = n.delivery_id
                returning j.delivery_id, j.lease_id, j.attempts, d.github_installation_id,
                    d.github_repository_id, d.github_run_id, d.run_attempt
                """, rows -> rows.next() ? new Work(rows.getObject("delivery_id", UUID.class),
                        rows.getObject("lease_id", UUID.class), rows.getInt("attempts"),
                        rows.getLong("github_installation_id"), rows.getLong("github_repository_id"),
                        rows.getLong("github_run_id"), rows.getInt("run_attempt")) : null,
                MAX_ATTEMPTS, UUID.randomUUID());
    }

    RepositoryTarget target(Work work) {
        return jdbc.query("""
                select r.id, r.github_full_name from repository r
                join github_installation i on i.id = r.installation_id
                where i.github_installation_id = ? and r.github_repository_id = ?
                    and r.github_accessible and r.github_full_name is not null
                """, rows -> rows.next() ? new RepositoryTarget(rows.getObject("id", UUID.class),
                        rows.getString("github_full_name")) : null, work.installationId(), work.repositoryId());
    }

    @Transactional
    public void complete(Work work, RepositoryTarget target, GitHubWorkflowClient.Attempt attempt) {
        if (!lockLease(work)) {
            return;
        }
        boolean stillAccessible = Boolean.TRUE.equals(jdbc.query("""
                select true from repository r join github_installation i on i.id = r.installation_id
                where r.id = ? and i.github_installation_id = ? and r.github_repository_id = ?
                    and r.github_accessible for share of r, i
                """, (ResultSetExtractor<Boolean>) rows -> rows.next(),
                target.id(), work.installationId(), work.repositoryId()));
        if (!stillAccessible) {
            finish(work, "failed", "repository_unavailable", null);
            return;
        }
        UUID attemptId = jdbc.query("""
                insert into workflow_run_attempt
                    (id, repository_id, github_run_id, attempt, github_workflow_id, head_sha, event,
                        status, conclusion, started_at, critical_path, workflow_audit, dependency_scan, compliance)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), cast(? as jsonb), cast(? as jsonb))
                on conflict (repository_id, github_run_id, attempt) do nothing
                returning id
                """, rows -> rows.next() ? rows.getObject(1, UUID.class) : null,
                UUID.randomUUID(), target.id(), work.runId(), work.attempt(), attempt.workflowId(),
                attempt.headSha(), attempt.event(), attempt.status(), attempt.conclusion(), attempt.startedAt(),
                serialize(attempt.analysis().criticalPath()), serialize(attempt.analysis().audit()),
                serialize(attempt.dependencyScan()), serialize(PolicyEvaluation.evaluate(attempt.analysis().audit(),
                        attempt.dependencyScan(), policy(target.id()))));
        if (attemptId == null) {
            finish(work, "completed", null, null);
            return;
        }
        jdbc.update("""
                insert into compliance_alert (id, organization_id, repository_id, attempt_id, status)
                select ?, r.organization_id, r.id, ?, a.compliance->>'status'
                from repository r join workflow_run_attempt a on a.id = ?
                where r.id = ? and a.compliance->>'status' in ('fail', 'incomplete')
                on conflict (attempt_id) do nothing
                """, UUID.randomUUID(), attemptId, attemptId, target.id());
        for (var job : attempt.jobs()) {
            UUID jobId = UUID.randomUUID();
            jdbc.update("""
                    insert into workflow_run_job
                        (id, attempt_id, github_job_id, name, status, conclusion, started_at, completed_at)
                    values (?, ?, ?, ?, ?, ?, ?, ?)
                    """, jobId, attemptId, job.id(), job.name(), job.status(), job.conclusion(),
                    job.startedAt(), job.completedAt());
            for (var step : job.steps()) {
                jdbc.update("""
                        insert into workflow_run_step
                            (job_id, step_number, name, status, conclusion, started_at, completed_at)
                        values (?, ?, ?, ?, ?, ?, ?)
                        """, jobId, step.number(), step.name(), step.status(), step.conclusion(),
                        step.startedAt(), step.completedAt());
            }
        }
        findings.observe(target.id(), attemptId, work, attempt);
        finish(work, "completed", null, null);
    }

    private String serialize(Record result) {
        try {
            return json.writeValueAsString(result);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not encode workflow analysis", invalid);
        }
    }

    private RepositorySecurityPolicy policy(UUID repositoryId) {
        return jdbc.query("""
                select require_workflow_audit, require_dependency_scan,
                    fail_on_workflow_findings, fail_on_dependency_findings
                from repository_security_policy where repository_id = ?
                """, rows -> rows.next() ? new RepositorySecurityPolicy(rows.getBoolean(1), rows.getBoolean(2),
                rows.getBoolean(3), rows.getBoolean(4)) : RepositorySecurityPolicy.defaults(), repositoryId);
    }

    @Transactional
    public void fail(Work work, String reason, OffsetDateTime retryAt, boolean rateLimited) {
        if (!lockLease(work)) {
            return;
        }
        if (rateLimited) {
            jdbc.update("""
                    insert into github_ingestion_rate_limit (github_installation_id, resume_at) values (?, ?)
                    on conflict (github_installation_id) do update
                    set resume_at = greatest(github_ingestion_rate_limit.resume_at, excluded.resume_at)
                    """, work.installationId(), retryAt);
        }
        String state = retryAt != null && work.claimCount() < MAX_ATTEMPTS ? "pending" : "failed";
        finish(work, state, reason, retryAt);
    }

    private boolean lockLease(Work work) {
        return Boolean.TRUE.equals(jdbc.query("""
                select true from github_workflow_ingestion_job where delivery_id = ?
                    and state = 'running' and lease_id = ? and leased_until > now() for update
                """, (ResultSetExtractor<Boolean>) rows -> rows.next(), work.deliveryId(), work.leaseId()));
    }

    private void finish(Work work, String state, String reason, OffsetDateTime availableAt) {
        jdbc.update("""
                update github_workflow_ingestion_job set state = ?, failure_code = ?, lease_id = null,
                    leased_until = null, available_at = coalesce(?, available_at)
                where delivery_id = ?
                """, state, reason, availableAt, work.deliveryId());
    }

    record Work(UUID deliveryId, UUID leaseId, int claimCount, long installationId, long repositoryId,
            long runId, int attempt) {}

    record RepositoryTarget(UUID id, String fullName) {}
}
