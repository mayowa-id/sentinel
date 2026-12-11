package com.sentinelci.github;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class DependencyFindingLifecycle {
    private final JdbcTemplate jdbc;

    DependencyFindingLifecycle(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void observe(UUID repositoryId, UUID attemptId, GitHubWorkflowIngestionStore.Work work,
            GitHubWorkflowClient.Attempt attempt) {
        var scan = attempt.dependencyScan();
        var observation = attempt.dependencyObservation();
        if (observation == null) {
            return;
        }
        UUID scope = jdbc.query("""
                insert into dependency_scan_scope (id, repository_id, github_workflow_id, branch,
                    latest_run_created_at, latest_run_id, latest_run_attempt)
                values (?, ?, ?, ?, ?, ?, ?)
                on conflict (repository_id, github_workflow_id, branch) do update
                set latest_run_created_at = excluded.latest_run_created_at,
                    latest_run_id = excluded.latest_run_id, latest_run_attempt = excluded.latest_run_attempt
                where dependency_scan_scope.latest_run_created_at < excluded.latest_run_created_at
                    or (dependency_scan_scope.latest_run_id = excluded.latest_run_id
                        and dependency_scan_scope.latest_run_attempt < excluded.latest_run_attempt)
                returning id
                """, rows -> rows.next() ? rows.getObject(1, UUID.class) : null,
                UUID.randomUUID(), repositoryId, attempt.workflowId(), observation.branch(), observation.runCreatedAt(),
                work.runId(), work.attempt());
        if (scope == null || !"scanned".equals(scan.status())) {
            return;
        }

        for (var finding : scan.findings()) {
            jdbc.update("""
                    insert into dependency_finding (scope_id, package_name, package_version, advisory_id,
                        opened_attempt_id, last_seen_attempt_id)
                    values (?, ?, ?, ?, ?, ?)
                    on conflict (scope_id, package_name, package_version, advisory_id) do update
                    set last_seen_attempt_id = excluded.last_seen_attempt_id, resolved_attempt_id = null
                    """, scope, finding.packageName(), finding.version(), finding.advisoryId(), attemptId, attemptId);
        }
        jdbc.update("""
                update dependency_finding set resolved_attempt_id = ?
                where scope_id = ? and resolved_attempt_id is null and last_seen_attempt_id <> ?
                """, attemptId, scope, attemptId);
    }
}
