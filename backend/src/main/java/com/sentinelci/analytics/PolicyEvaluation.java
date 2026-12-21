package com.sentinelci.analytics;

import java.util.ArrayList;
import java.util.List;

/** Evaluates security evidence without treating missing evidence as a pass. */
public final class PolicyEvaluation {
    private PolicyEvaluation() {}

    public static Result evaluate(WorkflowAudit.Result workflow, DependencyScan dependencies) {
        return evaluate(workflow, dependencies, RepositorySecurityPolicy.defaults());
    }

    public static Result evaluate(WorkflowAudit.Result workflow, DependencyScan dependencies,
            RepositorySecurityPolicy policy) {
        policy = policy == null ? RepositorySecurityPolicy.defaults() : policy;
        var violations = new ArrayList<Violation>();
        var incomplete = new ArrayList<String>();

        if (policy.requireWorkflowAudit() && (workflow == null || !"scanned".equals(workflow.status()))) {
            incomplete.add("workflow_audit:" + reason(workflow == null ? null : workflow.reason()));
        } else if (policy.failOnWorkflowFindings() && workflow != null && "scanned".equals(workflow.status())) {
            workflow.findings().forEach(f -> violations.add(new Violation("workflow_audit", f.rule(), f.location(), f.guidance())));
        }

        if (policy.requireDependencyScan() && (dependencies == null || !"scanned".equals(dependencies.status()))) {
            incomplete.add("dependency_scan:" + reason(dependencies == null ? null : dependencies.reason()));
        } else if (policy.failOnDependencyFindings() && dependencies != null && "scanned".equals(dependencies.status())) {
            dependencies.findings().forEach(f -> violations.add(new Violation("dependency_scan", f.advisoryId(), f.packageName(),
                    f.fixedVersions().isEmpty() ? "Review the advisory and upgrade the dependency." :
                            "Upgrade to a fixed version: " + String.join(", ", f.fixedVersions()))));
        }

        String status = !violations.isEmpty() ? "fail" : !incomplete.isEmpty() ? "incomplete" : "pass";
        return new Result(status, List.copyOf(violations), List.copyOf(incomplete));
    }

    private static String reason(String reason) {
        return reason == null || reason.isBlank() ? "evidence_unavailable" : reason;
    }

    public record Violation(String source, String rule, String location, String guidance) {}

    public record Result(String status, List<Violation> violations, List<String> incompleteEvidence) {}
}
