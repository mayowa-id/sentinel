package com.sentinelci.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.sentinelci.analytics.WorkflowCriticalPath.PathJob;
import com.sentinelci.analytics.WorkflowCriticalPath.Timing;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkflowCriticalPathTest {
    @Test
    void findsLongestDependencyChainThroughParallelFanIn() {
        var result = WorkflowCriticalPath.analyze("""
                jobs:
                  build:
                    name: Compile
                  lint: {}
                  test:
                    needs: build
                  deploy:
                    needs: [test, lint]
                """, List.of(new Timing("Compile", 1000L), new Timing("lint", 4000L),
                new Timing("test", 5000L), new Timing("deploy", 2000L)));

        assertThat(result.durationMs()).isEqualTo(8000L);
        assertThat(result.jobs()).extracting(PathJob::id).containsExactly("build", "test", "deploy");
    }

    @Test
    void rejectsCyclesAndUnknownDependencies() {
        for (String dependency : List.of("job", "unknown")) {
            var result = WorkflowCriticalPath.analyze("jobs: {job: {needs: " + dependency + "}}",
                    List.of(new Timing("job", 1L)));
            assertThat(result.reason()).isEqualTo("invalid_graph");
        }
    }

    @Test
    void marksUnsupportedGraphsAndIncompleteTimingsUnavailable() {
        assertThat(WorkflowCriticalPath.analyze("jobs: {job: {strategy: {matrix: {os: [linux]}}}}",
                List.of(new Timing("job", 1L))).reason()).isEqualTo("unsupported_workflow");
        assertThat(WorkflowCriticalPath.analyze("jobs: {job: {}}",
                List.of(new Timing("job", null))).reason()).isEqualTo("incomplete_job_timings");
        assertThat(WorkflowCriticalPath.analyze("jobs: {job: {}}",
                List.of(new Timing("different", 1L))).reason()).isEqualTo("unmatched_jobs");
    }
}
