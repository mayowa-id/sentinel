package com.sentinelci.github;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "sentinel.github.worker-enabled", havingValue = "true")
class GitHubWorkflowIngestionWorker {
    private static final Logger LOG = LoggerFactory.getLogger(GitHubWorkflowIngestionWorker.class);
    private final GitHubWorkflowIngestionStore store;
    private final GitHubWorkflowClient github;

    GitHubWorkflowIngestionWorker(GitHubWorkflowIngestionStore store, GitHubWorkflowClient github) {
        this.store = store;
        this.github = github;
    }

    @Scheduled(fixedDelayString = "${sentinel.github.worker-poll-delay:PT2S}")
    void ingestNext() {
        var work = store.claim();
        if (work == null) {
            return;
        }

        var target = store.target(work);
        if (target == null) {
            store.fail(work, "repository_unavailable", backoff(work.claimCount()), false);
            return;
        }
        GitHubWorkflowClient.Attempt attempt;
        try {
            attempt = github.fetch(work, target);
        } catch (GitHubWorkflowClient.Failure failure) {
            var retryAt = failure.retryable ? backoff(work.claimCount()) : null;
            if (failure.resumeAt != null && failure.resumeAt.isAfter(retryAt.toInstant())) {
                retryAt = failure.resumeAt.atOffset(ZoneOffset.UTC);
            }
            store.fail(work, failure.getMessage(), retryAt, failure.resumeAt != null);
            LOG.warn("GitHub ingestion deferred or rejected for delivery {} ({})",
                    work.deliveryId(), failure.getMessage());
            return;
        }
        store.complete(work, target, attempt);
    }

    private static OffsetDateTime backoff(int claimCount) {
        return OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(15L << (claimCount - 1));
    }
}

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "sentinel.github.worker-enabled", havingValue = "true")
class GitHubWorkflowScheduling {}
