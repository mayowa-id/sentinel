package com.sentinelci.analytics;

import java.util.Comparator;

record WorkflowRecommendation(String kind, String jobId, String jobName, long observedJobDurationMs,
        long modeledCriticalPathMs) {
    static WorkflowRecommendation forAttempt(String conclusion, WorkflowCriticalPath.Result path) {
        if (!"success".equals(conclusion) || !"available".equals(path.status())
                || path.durationMs() == null || path.durationMs() <= 0) {
            return null;
        }
        return path.jobs().stream()
                .filter(job -> job.durationMs() > 0)
                .min(Comparator.comparingLong(WorkflowCriticalPath.PathJob::durationMs).reversed()
                        .thenComparing(WorkflowCriticalPath.PathJob::id))
                .map(job -> new WorkflowRecommendation("profile_critical_path_job", job.id(), job.name(),
                        job.durationMs(), path.durationMs()))
                .orElse(null);
    }
}
