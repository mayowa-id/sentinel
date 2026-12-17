package com.sentinelci.analytics;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class RepositorySecurityPolicyStore {
    private final JdbcTemplate jdbc;

    RepositorySecurityPolicyStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    RepositorySecurityPolicy get(UUID userId, UUID organizationId, UUID repositoryId) {
        var rows = jdbc.query("""
                select p.require_workflow_audit, p.require_dependency_scan,
                    p.fail_on_workflow_findings, p.fail_on_dependency_findings
                from repository r join membership m on m.organization_id = r.organization_id and m.user_id = ?
                left join repository_security_policy p on p.repository_id = r.id
                where r.id = ? and r.organization_id = ? and r.github_accessible
                """, (row, i) -> new RepositorySecurityPolicy(row.getBoolean("require_workflow_audit"),
                row.getBoolean("require_dependency_scan"), row.getBoolean("fail_on_workflow_findings"),
                row.getBoolean("fail_on_dependency_findings")), userId, repositoryId, organizationId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    boolean save(UUID userId, UUID organizationId, UUID repositoryId, RepositorySecurityPolicy policy) {
        int changed = jdbc.update("""
                insert into repository_security_policy(repository_id, require_workflow_audit,
                    require_dependency_scan, fail_on_workflow_findings, fail_on_dependency_findings)
                select r.id, ?, ?, ?, ? from repository r join membership m
                    on m.organization_id = r.organization_id and m.user_id = ?
                where r.id = ? and r.organization_id = ? and r.github_accessible
                on conflict (repository_id) do update set require_workflow_audit = excluded.require_workflow_audit,
                    require_dependency_scan = excluded.require_dependency_scan,
                    fail_on_workflow_findings = excluded.fail_on_workflow_findings,
                    fail_on_dependency_findings = excluded.fail_on_dependency_findings, updated_at = now()
                """, policy.requireWorkflowAudit(), policy.requireDependencyScan(), policy.failOnWorkflowFindings(),
                policy.failOnDependencyFindings(), userId, repositoryId, organizationId);
        return changed > 0;
    }
}
