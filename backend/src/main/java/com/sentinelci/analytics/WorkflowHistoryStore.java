package com.sentinelci.analytics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class WorkflowHistoryStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    WorkflowHistoryStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<ConnectedRepository> repositories(UUID userId) {
        return jdbc.query("""
                select r.id, r.organization_id, r.github_full_name
                from membership m join repository r on r.organization_id = m.organization_id
                where m.user_id = ? and r.github_accessible and r.github_full_name is not null
                order by lower(r.github_full_name), r.id
                """, (row, index) -> new ConnectedRepository(row.getObject("id", UUID.class),
                        row.getObject("organization_id", UUID.class), row.getString("github_full_name")), userId);
    }

    record ConnectedRepository(UUID id, UUID organizationId, String fullName) {}

    List<DependencyFinding> findings(UUID userId, UUID organizationId, UUID repositoryId) {
        return jdbc.query("""
                select f.* from repository r
                join membership m on m.organization_id = r.organization_id and m.user_id = ?
                left join lateral (
                    select s.github_workflow_id, s.branch, d.package_name, d.package_version, d.advisory_id,
                        last_seen.github_run_id, last_seen.attempt, d.resolved_attempt_id is not null as resolved
                    from dependency_scan_scope s join dependency_finding d on d.scope_id = s.id
                    join workflow_run_attempt last_seen on last_seen.id = d.last_seen_attempt_id
                    where s.repository_id = r.id
                    order by resolved, s.github_workflow_id, s.branch, d.package_name, d.package_version, d.advisory_id
                    limit 100
                ) f on true
                where r.id = ? and r.organization_id = ? and r.github_accessible
                order by f.resolved, f.github_workflow_id, f.branch, f.package_name, f.package_version, f.advisory_id
                """, rows -> {
                    if (!rows.next()) {
                        return null;
                    }
                    List<DependencyFinding> findings = new ArrayList<>();
                    do {
                        if (rows.getString("advisory_id") != null) {
                            findings.add(new DependencyFinding(rows.getLong("github_workflow_id"),
                                    rows.getString("branch"), rows.getString("package_name"),
                                    rows.getString("package_version"), rows.getString("advisory_id"),
                                    rows.getLong("github_run_id"), rows.getInt("attempt"),
                                    rows.getBoolean("resolved") ? "resolved" : "open"));
                        }
                    } while (rows.next());
                    return findings;
                }, userId, repositoryId, organizationId);
    }

    record DependencyFinding(long githubWorkflowId, String branch, String packageName, String version,
            String advisoryId, long lastSeenRunId, int lastSeenAttempt, String status) {}

    List<Attempt> recent(UUID userId, UUID organizationId, UUID repositoryId, int limit, String complianceStatus) {
        return jdbc.query("""
                with authorized as (
                    select r.id from repository r join membership m on m.organization_id = r.organization_id
                    where r.id = ? and r.organization_id = ? and m.user_id = ? and r.github_accessible
                ), recent as (
                    select a.* from workflow_run_attempt a join authorized r on r.id = a.repository_id
                    where (cast(? as text) is null or a.compliance->>'status' = cast(? as text))
                    order by a.started_at desc nulls last, a.id desc limit ?
                )
                select a.id as attempt_id, a.github_run_id, a.attempt, a.github_workflow_id,
                    a.head_sha, a.event, a.status, a.conclusion, a.started_at, a.critical_path, a.workflow_audit,
                    a.dependency_scan, a.compliance,
                    j.github_job_id, j.name as job_name, j.status as job_status,
                    j.conclusion as job_conclusion, j.started_at as job_started_at, j.completed_at as job_completed_at
                from authorized r left join recent a on a.repository_id = r.id
                left join workflow_run_job j on j.attempt_id = a.id
                order by a.started_at desc nulls last, a.id desc, j.github_job_id
                """, rows -> {
                    if (!rows.next()) {
                        return null;
                    }
                    List<Attempt> attempts = new ArrayList<>();
                    Attempt current = null;
                    do {
                        UUID attemptId = rows.getObject("attempt_id", UUID.class);
                        if (attemptId == null) {
                            break;
                        }
                        if (current == null || !attemptId.equals(current.id())) {
                            var path = criticalPath(rows.getString("critical_path"));
                            String conclusion = rows.getString("conclusion");
                            current = new Attempt(attemptId, rows.getLong("github_run_id"),
                                    rows.getInt("attempt"), rows.getLong("github_workflow_id"),
                                    rows.getString("head_sha"), rows.getString("event"), rows.getString("status"),
                                    conclusion, rows.getObject("started_at", OffsetDateTime.class),
                                    path, WorkflowRecommendation.forAttempt(conclusion, path),
                                    audit(rows.getString("workflow_audit")),
                                    dependencyScan(rows.getString("dependency_scan")), compliance(rows.getString("compliance")),
                                    new ArrayList<>());
                            attempts.add(current);
                        }
                        Long jobId = rows.getObject("github_job_id", Long.class);
                        if (jobId != null) {
                            var start = rows.getObject("job_started_at", OffsetDateTime.class);
                            var end = rows.getObject("job_completed_at", OffsetDateTime.class);
                            Long duration = WorkflowCriticalPath.durationMs(start, end);
                            current.jobs().add(new Job(jobId, rows.getString("job_name"),
                                    rows.getString("job_status"), rows.getString("job_conclusion"),
                                    start, end, duration));
                        }
                    } while (rows.next());
                    return attempts;
                }, repositoryId, organizationId, userId, complianceStatus, complianceStatus, limit);
    }

    ComplianceSummary complianceSummary(UUID userId, UUID organizationId, UUID repositoryId) {
        var rows = jdbc.query("""
                select count(*) filter (where a.compliance->>'status' = 'pass') as passed,
                    count(*) filter (where a.compliance->>'status' = 'fail') as failed,
                    count(*) filter (where a.compliance->>'status' = 'incomplete') as incomplete,
                    count(a.id) as total
                from repository r join membership m on m.organization_id = r.organization_id and m.user_id = ?
                left join workflow_run_attempt a on a.repository_id = r.id
                where r.id = ? and r.organization_id = ? and r.github_accessible
                """, (row, i) -> new ComplianceSummary(row.getLong("total"), row.getLong("passed"),
                row.getLong("failed"), row.getLong("incomplete")), userId, repositoryId, organizationId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    record ComplianceSummary(long total, long passed, long failed, long incomplete) {}

    List<RepositoryCompliance> organizationCompliance(UUID userId, UUID organizationId) {
        return jdbc.query("""
                select r.id, r.github_full_name,
                    count(a.id) as total,
                    count(*) filter (where a.compliance->>'status' = 'pass') as passed,
                    count(*) filter (where a.compliance->>'status' = 'fail') as failed,
                    count(*) filter (where a.compliance->>'status' = 'incomplete') as incomplete
                from repository r join membership m on m.organization_id = r.organization_id and m.user_id = ?
                left join workflow_run_attempt a on a.repository_id = r.id
                where r.organization_id = ? and r.github_accessible and r.github_full_name is not null
                group by r.id, r.github_full_name
                order by failed desc, incomplete desc, lower(r.github_full_name)
                """, (row, i) -> new RepositoryCompliance(row.getObject("id", UUID.class),
                row.getString("github_full_name"), row.getLong("total"), row.getLong("passed"),
                row.getLong("failed"), row.getLong("incomplete")), userId, organizationId);
    }

    record RepositoryCompliance(UUID repositoryId, String fullName, long total, long passed, long failed,
            long incomplete) {}

    List<ComplianceTrend> complianceTrend(UUID userId, UUID organizationId, UUID repositoryId, int days) {
        return jdbc.query("""
                select a.started_at::date as day,
                    count(*) filter (where a.compliance->>'status' = 'pass') as passed,
                    count(*) filter (where a.compliance->>'status' = 'fail') as failed,
                    count(*) filter (where a.compliance->>'status' = 'incomplete') as incomplete
                from repository r join membership m on m.organization_id = r.organization_id and m.user_id = ?
                join workflow_run_attempt a on a.repository_id = r.id
                where r.id = ? and r.organization_id = ? and r.github_accessible
                    and a.started_at >= now() - (? * interval '1 day')
                group by a.started_at::date order by day
                """, (row, i) -> new ComplianceTrend(row.getObject("day", java.time.LocalDate.class),
                row.getLong("passed"), row.getLong("failed"), row.getLong("incomplete")),
                userId, repositoryId, organizationId, days);
    }

    record ComplianceTrend(java.time.LocalDate day, long passed, long failed, long incomplete) {}

    List<ComplianceAlert> alerts(UUID userId, UUID organizationId, int limit) {
        return jdbc.query("""
                select a.id, a.repository_id, r.github_full_name, a.attempt_id, a.status, a.created_at
                from compliance_alert a join repository r on r.id = a.repository_id
                join membership m on m.organization_id = a.organization_id and m.user_id = ?
                where a.organization_id = ? and a.acknowledged_at is null
                order by a.created_at desc limit ?
                """, (row, i) -> new ComplianceAlert(row.getObject("id", UUID.class),
                row.getObject("repository_id", UUID.class), row.getString("github_full_name"),
                row.getObject("attempt_id", UUID.class), row.getString("status"),
                row.getObject("created_at", java.time.OffsetDateTime.class)), userId, organizationId, limit);
    }

    record ComplianceAlert(UUID id, UUID repositoryId, String repository, UUID attemptId, String status,
            java.time.OffsetDateTime createdAt) {}

    private WorkflowCriticalPath.Result criticalPath(String value) {
        if (value == null) {
            return WorkflowCriticalPath.Result.unavailable("not_collected");
        }
        try {
            return json.readValue(value, WorkflowCriticalPath.Result.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not read critical path", invalid);
        }
    }

    private WorkflowAudit.Result audit(String value) {
        if (value == null) {
            return WorkflowAudit.Result.unavailable("not_collected");
        }
        try {
            return json.readValue(value, WorkflowAudit.Result.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not read workflow audit", invalid);
        }
    }

    private DependencyScan dependencyScan(String value) {
        if (value == null) {
            return DependencyScan.unavailable("not_collected");
        }
        try {
            return json.readValue(value, DependencyScan.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Could not read dependency scan", invalid);
        }
    }

    private PolicyEvaluation.Result compliance(String value) {
        if (value == null) return null;
        try { return json.readValue(value, PolicyEvaluation.Result.class); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Could not read compliance", invalid); }
    }

    record Attempt(UUID id, long githubRunId, int attempt, long githubWorkflowId, String headSha,
            String event, String status, String conclusion, OffsetDateTime startedAt,
            WorkflowCriticalPath.Result criticalPath, WorkflowRecommendation recommendation,
            WorkflowAudit.Result workflowAudit, DependencyScan dependencyScan, PolicyEvaluation.Result compliance,
            List<Job> jobs) {}

    record Job(long githubJobId, String name, String status, String conclusion, OffsetDateTime startedAt,
            OffsetDateTime completedAt, Long durationMs) {}
}
