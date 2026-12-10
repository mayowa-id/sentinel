package com.sentinelci.analytics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.error.YAMLException;

public final class WorkflowAudit {
    private WorkflowAudit() {}

    public static Result scan(String definition) {
        try {
            if (!(WorkflowYaml.load(definition) instanceof Map<?, ?> workflow)
                    || !(workflow.get("jobs") instanceof Map<?, ?> jobs)) {
                return Result.unavailable("invalid_workflow");
            }
            var findings = new ArrayList<Finding>();
            checkPermissions(workflow, "workflow", findings);
            for (var entry : jobs.entrySet()) {
                if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof Map<?, ?> job)) {
                    return Result.unavailable("invalid_workflow");
                }
                String location = "jobs." + id;
                checkPermissions(job, location, findings);
                checkReference(job.get("uses"), location, findings);
                if (job.get("steps") instanceof List<?> steps) {
                    for (int i = 0; i < steps.size(); i++) {
                        if (steps.get(i) instanceof Map<?, ?> step) {
                            checkReference(step.get("uses"), location + ".steps[" + i + "]", findings);
                        }
                    }
                }
            }
            return new Result("scanned", null, List.copyOf(findings));
        } catch (YAMLException | IllegalArgumentException invalid) {
            return Result.unavailable("invalid_workflow");
        }
    }

    private static void checkPermissions(Map<?, ?> scope, String location, List<Finding> findings) {
        if ("write-all".equals(scope.get("permissions"))) {
            findings.add(new Finding("write_all_permissions", location,
                    "Grant only the token permissions required by this workflow or job."));
        }
    }

    private static void checkReference(Object value, String location, List<Finding> findings) {
        if (!(value instanceof String reference) || reference.startsWith("./") || reference.startsWith("$/")) {
            return;
        }
        if (reference.startsWith("docker://")) {
            if (!reference.matches(".+@sha256:[a-fA-F0-9]{64}")) {
                findings.add(new Finding("unpinned_container_action", location,
                        "Pin the container action to a reviewed SHA-256 digest."));
            }
        } else if (!reference.matches(".+@[a-fA-F0-9]{40}")) {
            findings.add(new Finding("unpinned_action", location,
                    "Pin the external action or reusable workflow to a reviewed full commit SHA."));
        }
    }

    public record Finding(String rule, String location, String guidance) {}

    public record Result(String status, String reason, List<Finding> findings) {
        public static Result unavailable(String reason) {
            return new Result("unavailable", reason, List.of());
        }
    }
}
