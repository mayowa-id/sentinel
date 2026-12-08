package com.sentinelci.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.sentinelci.analytics.WorkflowCriticalPath.PathJob;
import com.sentinelci.analytics.WorkflowCriticalPath.Result;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkflowRecommendationTest {
    @Test
    void profilesLongestCriticalJobWithDeterministicTieBreak() {
        var path = new Result("available", null, 10_000L, List.of(
                new PathJob("z-build", "Build", 4_000),
                new PathJob("a-test", "Test", 4_000),
                new PathJob("publish", "Publish", 2_000)));

        assertThat(WorkflowRecommendation.forAttempt("success", path))
                .isEqualTo(new WorkflowRecommendation("profile_critical_path_job", "a-test", "Test", 4_000, 10_000));
    }

    @Test
    void withholdsAdviceOnFailedAttemptsAndMissingTimings() {
        var measured = new Result("available", null, 4_000L, List.of(new PathJob("build", "Build", 4_000)));
        var untimed = new Result("available", null, 0L, List.of(new PathJob("build", "Build", 0)));
        assertThat(WorkflowRecommendation.forAttempt("failure", measured)).isNull();
        assertThat(WorkflowRecommendation.forAttempt("success", untimed)).isNull();
        assertThat(WorkflowRecommendation.forAttempt("success", Result.unavailable("not_collected"))).isNull();
    }
}
