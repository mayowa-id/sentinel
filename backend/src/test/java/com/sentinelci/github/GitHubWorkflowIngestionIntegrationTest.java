package com.sentinelci.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sentinelci.analytics.DependencyScan;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class GitHubWorkflowIngestionIntegrationTest {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private GitHubWebhookInbox inbox;
    @Autowired
    private GitHubWorkflowIngestionStore store;

    private final GitHubWorkflowClient github = mock(GitHubWorkflowClient.class);
    private final UUID repository = UUID.randomUUID();

    @BeforeEach
    void connectRepository() {
        UUID organization = UUID.randomUUID();
        UUID installation = UUID.randomUUID();
        jdbc.update("insert into organization (id, name) values (?, 'Test Workspace')", organization);
        jdbc.update("insert into github_installation values (?, ?, 700)", installation, organization);
        jdbc.update("""
                insert into repository (id, organization_id, installation_id, github_repository_id, github_full_name)
                values (?, ?, ?, 900, 'sample/api')
                """, repository, organization, installation);
    }

    @Test
    void persistsJobsAndStepsOncePerAttemptAndKeepsRerunsDistinct() {
        when(github.fetch(any(), any())).thenReturn(snapshot());
        var worker = new GitHubWorkflowIngestionWorker(store, github);
        UUID first = enqueue(1);
        worker.ingestNext();
        UUID duplicate = enqueue(1);
        worker.ingestNext();
        UUID rerun = enqueue(2);
        worker.ingestNext();

        assertThat(jdbc.queryForList("""
                select attempt from workflow_run_attempt where repository_id = ? order by attempt
                """, Integer.class, repository)).containsExactly(1, 2);
        assertThat(jdbc.queryForList("""
                select s.name from workflow_run_step s join workflow_run_job j on j.id = s.job_id
                join workflow_run_attempt a on a.id = j.attempt_id where a.repository_id = ?
                """, String.class, repository)).containsExactly("Validate", "Validate");
        assertThat(List.of(state(first), state(duplicate), state(rerun))).containsOnly("completed");
        assertThat(jdbc.queryForList("""
                select critical_path ->> 'reason' from workflow_run_attempt where repository_id = ?
                """, String.class, repository)).containsExactly("fixture", "fixture");
        assertThat(jdbc.queryForList("""
                select workflow_audit ->> 'reason' from workflow_run_attempt where repository_id = ?
                """, String.class, repository)).containsExactly("fixture", "fixture");
    }

    @Test
    void resumesAfterInstallationRateLimitExpires() {
        when(github.fetch(any(), any()))
                .thenThrow(new GitHubWorkflowClient.Failure("github_rate_limit", true, Instant.now().plusSeconds(90)))
                .thenReturn(snapshot());
        var worker = new GitHubWorkflowIngestionWorker(store, github);
        UUID delivery = enqueue(1);
        worker.ingestNext();
        assertThat(state(delivery)).isEqualTo("pending");
        assertThat(store.claim()).isNull();

        jdbc.update("update github_workflow_ingestion_job set available_at = now() where delivery_id = ?", delivery);
        assertThat(store.claim()).isNull();
        jdbc.update("update github_ingestion_rate_limit set resume_at = now() where github_installation_id = 700");
        worker.ingestNext();
        assertThat(state(delivery)).isEqualTo("completed");
        assertThat(jdbc.queryForObject("select attempts from github_workflow_ingestion_job where delivery_id = ?",
                Integer.class, delivery)).isEqualTo(2);
    }

    @Test
    void expiredLeaseCannotPersistAfterAnotherWorkerClaimsDelivery() {
        UUID delivery = enqueue(1);
        var original = store.claim();
        var target = store.target(original);
        jdbc.update("""
                update github_workflow_ingestion_job set leased_until = now() - interval '1 second'
                where delivery_id = ?
                """, delivery);
        var recovered = store.claim();
        assertThat(recovered.leaseId()).isNotEqualTo(original.leaseId());
        store.complete(original, target, snapshot());
        assertThat(state(delivery)).isEqualTo("running");
        assertThat(attemptCount()).isZero();
        store.complete(recovered, target, snapshot());
        assertThat(state(delivery)).isEqualTo("completed");
        assertThat(attemptCount()).isEqualTo(1);
    }

    @Test
    void deniedRepositoryNeverReachesGitHub() {
        UUID delivery = enqueue(1);
        jdbc.update("update repository set github_accessible = false where id = ?", repository);
        new GitHubWorkflowIngestionWorker(store, github).ingestNext();
        assertThat(state(delivery)).isEqualTo("pending");
        assertThat(attemptCount()).isZero();
        verifyNoInteractions(github);
    }

    private UUID enqueue(int attempt) {
        return enqueue(500, attempt);
    }

    @Test
    void deduplicatesResolvesAndReopensFindingsWithoutAcceptingStaleEvidence() {
        var finding = new DependencyScan.Finding("sample", "1.0.0", "GHSA-aaaa-bbbb-cccc", List.of("2.0.0"));
        var affected = new DependencyScan("scanned", null, List.of(finding));
        var clean = new DependencyScan("scanned", null, List.of());
        var partial = new DependencyScan("partial", "finding_limit", List.of());
        when(github.fetch(any(), any())).thenReturn(
                observation(44, 1, affected), observation(44, 2, affected),
                observation(44, 4, partial), observation(44, 3, clean),
                observation(45, 5, clean), observation(44, 6, clean), observation(44, 7, affected));
        var worker = new GitHubWorkflowIngestionWorker(store, github);
        for (long run = 501; run <= 505; run++) {
            enqueue(run, 1);
            worker.ingestNext();
        }
        assertThat(jdbc.queryForList("select resolved_attempt_id is null from dependency_finding",
                Boolean.class)).containsExactly(true);
        enqueue(506, 1);
        worker.ingestNext();
        assertThat(jdbc.queryForList("select resolved_attempt_id is null from dependency_finding",
                Boolean.class)).containsExactly(false);
        enqueue(507, 1);
        worker.ingestNext();
        assertThat(jdbc.queryForList("""
                select opened.github_run_id as opened_run, last_seen.github_run_id as last_run,
                    f.resolved_attempt_id is null as open
                from dependency_finding f
                join workflow_run_attempt opened on opened.id = f.opened_attempt_id
                join workflow_run_attempt last_seen on last_seen.id = f.last_seen_attempt_id
                """)).singleElement().satisfies(row -> assertThat(row)
                        .containsEntry("opened_run", 501L).containsEntry("last_run", 507L).containsEntry("open", true));
    }

    private static GitHubWorkflowClient.Attempt observation(long workflow, int hour, DependencyScan scan) {
        var created = OffsetDateTime.parse("2026-12-02T00:00:00Z").plusHours(hour);
        return new GitHubWorkflowClient.Attempt(workflow, "fixture", "push", "completed", "success",
                created, List.of(), GitHubWorkflowClient.WorkflowAnalysis.unavailable("fixture"),
                scan, new GitHubWorkflowClient.DependencyObservation("main", created));
    }

    private UUID enqueue(long run, int attempt) {
        UUID delivery = UUID.randomUUID();
        inbox.enqueue(delivery, 700, 900, run, attempt);
        return delivery;
    }

    private String state(UUID delivery) {
        return jdbc.queryForObject("select state from github_workflow_ingestion_job where delivery_id = ?",
                String.class, delivery);
    }

    private Integer attemptCount() {
        return jdbc.queryForObject("select count(*) from workflow_run_attempt where repository_id = ?",
                Integer.class, repository);
    }

    private static GitHubWorkflowClient.Attempt snapshot() {
        var step = new GitHubWorkflowClient.Step(1, "Validate", "completed", "success", null, null);
        var job = new GitHubWorkflowClient.Job(11, "CI", "completed", "success", null, null, List.of(step));
        return new GitHubWorkflowClient.Attempt(44, "fixture-sha", "push", "completed", "success",
                null, List.of(job), GitHubWorkflowClient.WorkflowAnalysis.unavailable("fixture"),
                DependencyScan.unavailable("scanner_disabled"), null);
    }
}
