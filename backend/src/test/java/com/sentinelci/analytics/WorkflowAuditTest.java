package com.sentinelci.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WorkflowAuditTest {
    @Test
    void flagsBroadPermissionsAndMutableReferences() {
        var result = WorkflowAudit.scan("""
                permissions: write-all
                jobs:
                  build:
                    permissions: write-all
                    steps:
                      - uses: example/tool@v1
                      - uses: example/tool@1234567890123456789012345678901234567890
                      - uses: ./local-action
                      - uses: docker://example/tool:latest
                  reusable:
                    uses: example/workflows/.github/workflows/build.yml@main
                """);
        assertThat(result.status()).isEqualTo("scanned");
        assertThat(result.findings()).extracting(WorkflowAudit.Finding::rule).containsExactly(
                "write_all_permissions", "write_all_permissions", "unpinned_action",
                "unpinned_container_action", "unpinned_action");
        assertThat(result.findings().get(2).location()).isEqualTo("jobs.build.steps[0]");
    }

    @Test
    void distinguishesNoFindingsFromUnavailableYaml() {
        assertThat(WorkflowAudit.scan("jobs: {build: {}}").findings()).isEmpty();
        assertThat(WorkflowAudit.scan("jobs: [").status()).isEqualTo("unavailable");
        assertThat(WorkflowAudit.scan("jobs: {}\njobs: {}").status()).isEqualTo("unavailable");
    }
}
