package com.sentinelci.analytics;

public record RepositorySecurityPolicy(
        boolean requireWorkflowAudit,
        boolean requireDependencyScan,
        boolean failOnWorkflowFindings,
        boolean failOnDependencyFindings) {
    public static RepositorySecurityPolicy defaults() {
        return new RepositorySecurityPolicy(true, true, true, true);
    }
}
