package com.sentinelci.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyEvaluationTest {
    @Test
    void passesOnlyWhenBothEvidenceSourcesAreCompleteAndClean() {
        var result = PolicyEvaluation.evaluate(
                new WorkflowAudit.Result("scanned", null, List.of()),
                new DependencyScan("scanned", null, List.of()));

        assertThat(result.status()).isEqualTo("pass");
    }

    @Test
    void failsOnAnySecurityViolation() {
        var result = PolicyEvaluation.evaluate(
                new WorkflowAudit.Result("scanned", null,
                        List.of(new WorkflowAudit.Finding("unpinned_action", "jobs.build", "pin it"))),
                new DependencyScan("scanned", null,
                        List.of(new DependencyScan.Finding("log4j", "2.0", "GHSA-test", List.of("2.1")))));

        assertThat(result.status()).isEqualTo("fail");
        assertThat(result.violations()).hasSize(2);
    }

    @Test
    void keepsMissingEvidenceIncomplete() {
        var result = PolicyEvaluation.evaluate(
                WorkflowAudit.Result.unavailable("invalid_workflow"),
                DependencyScan.unavailable("scanner_not_configured"));

        assertThat(result.status()).isEqualTo("incomplete");
        assertThat(result.incompleteEvidence()).containsExactly(
                "workflow_audit:invalid_workflow", "dependency_scan:scanner_not_configured");
    }
}
