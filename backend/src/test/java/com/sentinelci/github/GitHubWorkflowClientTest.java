package com.sentinelci.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelci.analytics.DependencyScan;
import com.sentinelci.github.GitHubWorkflowIngestionStore.RepositoryTarget;
import com.sentinelci.github.GitHubWorkflowIngestionStore.Work;
import java.security.KeyPairGenerator;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubWorkflowClientTest {
    private static final String ATTEMPT = "https://api.github.com/repos/sample/api/actions/runs/500/attempts/2";
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final Work work = new Work(UUID.randomUUID(), UUID.randomUUID(), 1, 700, 900, 500, 2);
    private final RepositoryTarget target = new RepositoryTarget(UUID.randomUUID(), "sample/api");

    @Test
    void requestsScopedTokenAndFetchesExactAttemptWithSteps() throws Exception {
        server.expect(requestTo("https://api.github.com/app/installations/700/access_tokens"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"repository_ids\":[900],\"permissions\":{\"actions\":\"read\"}}"))
                .andRespond(withSuccess("{\"token\":\"fixture-installation-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ATTEMPT)).andExpect(header("Authorization", "Bearer fixture-installation-token"))
                .andRespond(withSuccess("""
                        {"id":500,"run_attempt":2,"repository":{"id":900},"head_repository":{"id":900},
                        "workflow_id":9,"head_sha":"1234567890123456789012345678901234567890",
                        "path":".github/workflows/ci.yml","event":"push","status":"completed","conclusion":"success"}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(ATTEMPT + "/jobs?per_page=100&page=1"))
                .andRespond(withSuccess("""
                        {"total_count":1,"jobs":[{"id":11,"run_id":500,"name":"CI","status":"completed",
                        "started_at":"2026-12-02T00:00:00Z","completed_at":"2026-12-02T00:00:02Z",
                        "steps":[{"number":1,"name":"Validate","status":"completed"}]}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/app/installations/700/access_tokens"))
                .andExpect(content().json("{\"repository_ids\":[900],\"permissions\":{\"contents\":\"read\"}}"))
                .andRespond(withSuccess("{\"token\":\"fixture-contents-token\"}", MediaType.APPLICATION_JSON));
        String yaml = Base64.getEncoder().encodeToString(
                "permissions: write-all\njobs: {ci: {name: CI}}".getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo("https://api.github.com/repos/sample/api/contents/.github/workflows/ci.yml"
                + "?ref=1234567890123456789012345678901234567890"))
                .andExpect(header("Authorization", "Bearer fixture-contents-token"))
                .andRespond(withSuccess("""
                        {"type":"file","path":".github/workflows/ci.yml","encoding":"base64","content":"%s"}
                        """.formatted(yaml), MediaType.APPLICATION_JSON));
        var attempt = client().fetch(work, target);
        assertThat(attempt.workflowId()).isEqualTo(9);
        assertThat(attempt.analysis().criticalPath().durationMs()).isEqualTo(2000L);
        assertThat(attempt.analysis().audit().findings()).singleElement()
                .satisfies(finding -> assertThat(finding.rule()).isEqualTo("write_all_permissions"));
        assertThat(attempt.jobs()).singleElement().satisfies(job ->
                assertThat(job.steps()).singleElement().satisfies(step -> assertThat(step.name()).isEqualTo("Validate")));
        server.verify();
    }

    @Test
    void scansRootLockfileAtTheExactCommit() throws Exception {
        String sha = "1234567890123456789012345678901234567890";
        String tokenUrl = "https://api.github.com/app/installations/700/access_tokens";
        server.expect(requestTo(tokenUrl))
                .andRespond(withSuccess("{\"token\":\"actions-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ATTEMPT)).andRespond(withSuccess("""
                {"id":500,"run_attempt":2,"repository":{"id":900},"head_repository":{"id":900},
                 "workflow_id":9,"head_sha":"%s","event":"push","status":"completed"}
                """.formatted(sha), MediaType.APPLICATION_JSON));
        server.expect(requestTo(ATTEMPT + "/jobs?per_page=100&page=1"))
                .andRespond(withSuccess("{\"total_count\":0,\"jobs\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(tokenUrl))
                .andExpect(content().json("{\"repository_ids\":[900],\"permissions\":{\"contents\":\"read\"}}"))
                .andRespond(withSuccess("{\"token\":\"contents-token\"}", MediaType.APPLICATION_JSON));
        byte[] lockfile = "{\"lockfileVersion\":3}".getBytes(StandardCharsets.UTF_8);
        server.expect(requestTo("https://api.github.com/repos/sample/api/contents/package-lock.json?ref=" + sha))
                .andExpect(header("Authorization", "Bearer contents-token"))
                .andRespond(withSuccess("""
                        {"type":"file","path":"package-lock.json","encoding":"base64","content":"%s"}
                        """.formatted(Base64.getEncoder().encodeToString(lockfile)), MediaType.APPLICATION_JSON));

        var scanner = mock(OsvDependencyScanner.class);
        var scanned = new DependencyScan("scanned", null, java.util.List.of());
        when(scanner.enabled()).thenReturn(true);
        when(scanner.scan(org.mockito.AdditionalMatchers.aryEq(lockfile))).thenReturn(scanned);
        assertThat(client(scanner).fetch(work, target).dependencyScan()).isEqualTo(scanned);
        server.verify();
    }

    @Test
    void usesRetryAfterFromRateLimitedGitHubResponse() throws Exception {
        server.expect(requestTo("https://api.github.com/app/installations/700/access_tokens"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "120"));
        Instant earliest = Instant.now().plusSeconds(120);
        var client = client();
        assertThatThrownBy(() -> client.fetch(work, target)).isInstanceOfSatisfying(
                GitHubWorkflowClient.Failure.class, failure -> {
                    assertThat(failure.retryable).isTrue();
                    assertThat(failure.resumeAt).isAfterOrEqualTo(earliest);
                });
        server.verify();
    }

    private GitHubWorkflowClient client() throws Exception {
        return client(new OsvDependencyScanner(new ObjectMapper(), "", ""));
    }

    private GitHubWorkflowClient client(OsvDependencyScanner scanner) throws Exception {
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        return new GitHubWorkflowClient(builder.build(), new ObjectMapper(), "fixture-client", key, scanner);
    }
}
