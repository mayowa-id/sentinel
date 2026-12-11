package com.sentinelci.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelci.analytics.DependencyScan;
import com.sentinelci.analytics.WorkflowCriticalPath;
import com.sentinelci.analytics.WorkflowAudit;
import com.sentinelci.github.GitHubWorkflowIngestionStore.RepositoryTarget;
import com.sentinelci.github.GitHubWorkflowIngestionStore.Work;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnProperty(name = "sentinel.github.worker-enabled", havingValue = "true")
class GitHubWorkflowClient {
    private static final String API = "https://api.github.com";
    private static final MediaType GITHUB_JSON = MediaType.parseMediaType("application/vnd.github+json");
    private static final String RUN_PATH = "/repos/{owner}/{repo}/actions/runs/{run}/attempts/{attempt}";
    private final RestClient http;
    private final ObjectMapper json;
    private final String clientId;
    private final PrivateKey privateKey;
    private final OsvDependencyScanner scanner;

    @Autowired
    GitHubWorkflowClient(ObjectMapper json, @Value("${sentinel.github.client-id:}") String clientId,
            @Value("${sentinel.github.private-key-file:}") String keyPath, OsvDependencyScanner scanner) {
        this(createClient(), json, clientId, loadKey(keyPath), scanner);
        if (clientId.isBlank()) {
            throw new IllegalArgumentException("A GitHub App client ID is required for workflow ingestion");
        }
    }

    GitHubWorkflowClient(RestClient http, ObjectMapper json, String clientId, PrivateKey privateKey,
            OsvDependencyScanner scanner) {
        this.http = http;
        this.json = json;
        this.clientId = clientId;
        this.privateKey = privateKey;
        this.scanner = scanner;
    }

    Attempt fetch(Work work, RepositoryTarget target) {
        String[] name = target.fullName().split("/", -1);
        if (name.length != 2 || !name[0].matches("[A-Za-z0-9-]+")
                || !name[1].matches("[A-Za-z0-9_.-]+") || name[1].equals(".") || name[1].equals("..")) {
            throw new Failure("invalid_repository", false, null);
        }
        try {
            String token = installationToken(work, "actions");
            JsonNode run = get(token, RUN_PATH, name[0], name[1], work.runId(), work.attempt());
            if (id(run, "id") != work.runId() || id(run, "run_attempt") != work.attempt()
                    || id(run.path("repository"), "id") != work.repositoryId()) {
                throw new Failure("github_identity_mismatch", false, null);
            }
            String status = requiredText(run, "status");
            if (!"completed".equals(status)) {
                throw new Failure("github_attempt_pending", true, null);
            }
            String sha = requiredText(run, "head_sha");
            String event = requiredText(run, "event");
            var jobs = jobs(token, name, work);
            return new Attempt(id(run, "workflow_id"), sha, event,
                    status, text(run, "conclusion"), time(run, "run_started_at"),
                    jobs, analyzeWorkflow(work, name, run, event, sha, jobs),
                    scanDependencies(work, name, run, sha), dependencyObservation(work, name, token, run, event));
        } catch (RestClientResponseException response) {
            throw classify(response);
        } catch (RestClientException unavailable) {
            throw new Failure("github_transport", true, null);
        } catch (DateTimeParseException invalid) {
            throw malformed();
        }
    }

    private DependencyObservation dependencyObservation(Work work, String[] name, String token, JsonNode run,
            String event) {
        String branch = run.path("head_branch").asText("");
        if (!scanner.enabled() || !"push".equals(event) || branch.isBlank() || branch.length() > 255
                || run.path("head_repository").path("id").asLong() != work.repositoryId()
                || run.path("path").asText("").contains("@refs/tags/")) {
            return null;
        }
        try {
            OffsetDateTime created = time(run, "created_at");
            if (created == null) {
                return null;
            }
            String defaultBranch = run.path("repository").path("default_branch").asText("");
            if (defaultBranch.isBlank()) {
                JsonNode repository = get(token, "/repos/{owner}/{repo}", name[0], name[1]);
                if (id(repository, "id") != work.repositoryId()) {
                    return null;
                }
                defaultBranch = repository.path("default_branch").asText();
            }
            return branch.equals(defaultBranch) ? new DependencyObservation(branch, created) : null;
        } catch (RestClientException | DateTimeParseException | Failure invalid) {
            return null;
        }
    }

    private DependencyScan scanDependencies(Work work, String[] name, JsonNode run, String sha) {
        if (!scanner.enabled()) {
            return DependencyScan.unavailable("scanner_disabled");
        }
        if (run.path("head_repository").path("id").asLong() != work.repositoryId()
                || !sha.matches("[a-fA-F0-9]{40}")) {
            return DependencyScan.unavailable("unverified_commit");
        }
        String token;
        try {
            token = installationToken(work, "contents");
        } catch (RestClientException | Failure unavailable) {
            return DependencyScan.unavailable("lockfile_unavailable");
        }
        try {
            JsonNode file = get(token, "/repos/{owner}/{repo}/contents/package-lock.json?ref={sha}",
                    name[0], name[1], sha);
            String content = file.path("content").asText("");
            if (!"file".equals(file.path("type").asText()) || !"package-lock.json".equals(file.path("path").asText())
                    || !"base64".equals(file.path("encoding").asText()) || content.length() > 1_400_000) {
                return DependencyScan.unavailable("unsupported_lockfile");
            }
            return scanner.scan(Base64.getDecoder().decode(content.replace("\n", "").replace("\r", "")));
        } catch (RestClientResponseException response) {
            return DependencyScan.unavailable(response.getStatusCode().value() == 404
                    ? "lockfile_not_found" : "lockfile_unavailable");
        } catch (RestClientException | Failure | IllegalArgumentException unavailable) {
            return DependencyScan.unavailable("lockfile_unavailable");
        }
    }

    private WorkflowAnalysis analyzeWorkflow(Work work, String[] name, JsonNode run, String event,
            String sha, List<Job> jobs) {
        String path = run.path("path").asText("").split("@", 2)[0];
        if (!(event.equals("push") || event.equals("workflow_dispatch"))
                || run.path("head_repository").path("id").asLong() != work.repositoryId()
                || !sha.matches("[a-fA-F0-9]{40}")
                || !path.matches("\\.github/workflows/[A-Za-z0-9_.-]+\\.ya?ml")) {
            return WorkflowAnalysis.unavailable("unverified_workflow_revision");
        }
        try {
            String token = installationToken(work, "contents");
            JsonNode file = get(token, "/repos/{owner}/{repo}/contents/" + path + "?ref={sha}",
                    name[0], name[1], sha);
            String content = file.path("content").asText("");
            if (!"file".equals(file.path("type").asText()) || !"base64".equals(file.path("encoding").asText())
                    || !path.equals(file.path("path").asText()) || content.isBlank() || content.length() > 350_000) {
                return WorkflowAnalysis.unavailable("workflow_definition_unavailable");
            }
            byte[] definition = Base64.getDecoder().decode(content.replace("\n", "").replace("\r", ""));
            var timings = jobs.stream().map(job -> new WorkflowCriticalPath.Timing(job.name(),
                    "skipped".equals(job.conclusion()) ? null
                            : WorkflowCriticalPath.durationMs(job.startedAt(), job.completedAt()))).toList();
            String yaml = new String(definition, StandardCharsets.UTF_8);
            return new WorkflowAnalysis(WorkflowCriticalPath.analyze(yaml, timings), WorkflowAudit.scan(yaml));
        } catch (RestClientException | Failure | IllegalArgumentException unavailable) {
            return WorkflowAnalysis.unavailable("workflow_definition_unavailable");
        }
    }

    private List<Job> jobs(String token, String[] name, Work work) {
        var jobs = new ArrayList<Job>();
        var seen = new HashSet<Long>();
        for (int page = 1; page <= 20; page++) {
            JsonNode response = get(token, RUN_PATH + "/jobs?per_page=100&page={page}",
                    name[0], name[1], work.runId(), work.attempt(), page);
            JsonNode values = response.path("jobs");
            JsonNode total = response.path("total_count");
            if (!values.isArray() || !total.canConvertToInt() || !total.isIntegralNumber()
                    || total.intValue() < 0) {
                throw malformed();
            }
            for (JsonNode job : values) {
                long jobId = id(job, "id");
                if (id(job, "run_id") != work.runId() || !seen.add(jobId)
                        || (job.hasNonNull("run_attempt") && id(job, "run_attempt") != work.attempt())) {
                    throw malformed();
                }
                jobs.add(new Job(jobId, requiredText(job, "name"), requiredText(job, "status"),
                        text(job, "conclusion"), time(job, "started_at"), time(job, "completed_at"), steps(job)));
            }
            if (jobs.size() == total.intValue()) {
                return List.copyOf(jobs);
            }
            if (values.size() < 100 || jobs.size() > total.intValue()) {
                throw malformed();
            }
        }
        throw new Failure("github_pagination_limit", false, null);
    }

    private static List<Step> steps(JsonNode job) {
        var steps = new ArrayList<Step>();
        var seen = new HashSet<Integer>();
        JsonNode values = job.path("steps");
        if (values.isMissingNode() || values.isNull()) {
            return List.of();
        }
        if (!values.isArray()) {
            throw malformed();
        }
        for (JsonNode step : values) {
            long number = id(step, "number");
            if (number > Integer.MAX_VALUE || !seen.add((int) number)) {
                throw malformed();
            }
            steps.add(new Step((int) number, requiredText(step, "name"), requiredText(step, "status"),
                    text(step, "conclusion"), time(step, "started_at"), time(step, "completed_at")));
        }
        return List.copyOf(steps);
    }

    private String installationToken(Work work, String permission) {
        JsonNode response = http.post().uri(API + "/app/installations/{id}/access_tokens", work.installationId())
                .headers(headers -> githubHeaders(headers, jwt()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("repository_ids", List.of(work.repositoryId()), "permissions", Map.of(permission, "read")))
                .retrieve().body(JsonNode.class);
        return requiredText(response == null ? json.nullNode() : response, "token");
    }

    private JsonNode get(String token, String path, Object... variables) {
        JsonNode value = http.get().uri(API + path, variables).headers(headers -> githubHeaders(headers, token))
                .retrieve().body(JsonNode.class);
        if (value == null || !value.isObject()) {
            throw malformed();
        }
        return value;
    }

    private static void githubHeaders(HttpHeaders headers, String token) {
        headers.setBearerAuth(token);
        headers.setAccept(List.of(GITHUB_JSON));
        headers.set("X-GitHub-Api-Version", "2026-03-10");
    }

    private String jwt() {
        var now = Instant.now();
        var encoder = Base64.getUrlEncoder().withoutPadding();
        try {
            String header = encoder.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}"
                    .getBytes(StandardCharsets.UTF_8));
            String payload = encoder.encodeToString(json.writeValueAsBytes(Map.of("iss", clientId,
                    "iat", now.minusSeconds(60).getEpochSecond(), "exp", now.plusSeconds(480).getEpochSecond())));
            String input = header + "." + payload;
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(privateKey);
            signature.update(input.getBytes(StandardCharsets.US_ASCII));
            return input + "." + encoder.encodeToString(signature.sign());
        } catch (GeneralSecurityException | IOException failed) {
            throw new Failure("github_app_signing_failed", false, null);
        }
    }

    static Failure classify(RestClientResponseException response) {
        var headers = response.getResponseHeaders();
        int status = response.getStatusCode().value();
        String retry = headers == null ? null : headers.getFirst("Retry-After");
        boolean exhausted = headers != null && "0".equals(headers.getFirst("X-RateLimit-Remaining"));
        if (status == 429 || (status == 403 && (retry != null || exhausted))) {
            Instant resume = Instant.now().plusSeconds(60);
            try {
                if (retry != null) {
                    resume = Instant.now().plusSeconds(Math.max(1, Long.parseLong(retry)));
                } else if (exhausted && headers.getFirst("X-RateLimit-Reset") != null) {
                    resume = Instant.ofEpochSecond(Long.parseLong(headers.getFirst("X-RateLimit-Reset")));
                }
            } catch (NumberFormatException | java.time.DateTimeException | ArithmeticException ignored) {
                // The default delay handles missing or invalid timing headers.
            }
            return new Failure("github_rate_limit", true, resume);
        }
        return new Failure("github_http_" + status, status >= 500 || status == 404, null);
    }

    private static RestClient createClient() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory).build();
    }

    private static PrivateKey loadKey(String path) {
        if (path.isBlank()) {
            throw new IllegalArgumentException("A GitHub App private-key file is required for workflow ingestion");
        }
        try {
            String pem = Files.readString(Path.of(path));
            String encoded = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)));
        } catch (IllegalArgumentException | GeneralSecurityException | IOException failed) {
            throw new IllegalArgumentException("Could not load the GitHub App PKCS#8 RSA private key");
        }
    }

    private static long id(JsonNode json, String field) {
        JsonNode value = json.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw malformed();
        }
        return value.longValue();
    }

    private static String requiredText(JsonNode json, String field) {
        String value = text(json, field);
        if (value == null || value.isBlank()) {
            throw malformed();
        }
        return value;
    }

    private static String text(JsonNode json, String field) {
        JsonNode value = json.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.textValue().length() > 4096) {
            throw malformed();
        }
        return value.textValue();
    }

    private static OffsetDateTime time(JsonNode json, String field) {
        String value = text(json, field);
        return value == null ? null : OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC);
    }

    private static Failure malformed() {
        return new Failure("github_incomplete_response", true, null);
    }

    record Attempt(long workflowId, String headSha, String event, String status, String conclusion,
            OffsetDateTime startedAt, List<Job> jobs, WorkflowAnalysis analysis, DependencyScan dependencyScan,
            DependencyObservation dependencyObservation) {}

    record DependencyObservation(String branch, OffsetDateTime runCreatedAt) {}

    record WorkflowAnalysis(WorkflowCriticalPath.Result criticalPath, WorkflowAudit.Result audit) {
        static WorkflowAnalysis unavailable(String reason) {
            return new WorkflowAnalysis(WorkflowCriticalPath.Result.unavailable(reason),
                    WorkflowAudit.Result.unavailable(reason));
        }
    }

    record Job(long id, String name, String status, String conclusion, OffsetDateTime startedAt,
            OffsetDateTime completedAt, List<Step> steps) {}

    record Step(int number, String name, String status, String conclusion, OffsetDateTime startedAt,
            OffsetDateTime completedAt) {}

    static final class Failure extends RuntimeException {
        final boolean retryable;
        final Instant resumeAt;

        Failure(String code, boolean retryable, Instant resumeAt) {
            super(code);
            this.retryable = retryable;
            this.resumeAt = resumeAt;
        }
    }
}
