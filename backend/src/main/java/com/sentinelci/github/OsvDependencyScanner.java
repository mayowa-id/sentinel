package com.sentinelci.github;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelci.analytics.DependencyScan;
import com.sentinelci.analytics.DependencyScan.Finding;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class OsvDependencyScanner {
    static final int MAX_LOCKFILE_BYTES = 1_000_000;
    private static final int MAX_OUTPUT_BYTES = 4_000_000;
    private final ObjectMapper json;
    private final String image;
    private final String cache;

    OsvDependencyScanner(ObjectMapper json, @Value("${sentinel.osv.image:}") String image,
            @Value("${sentinel.osv.cache-directory:}") String cache) {
        this.json = json;
        this.image = image;
        this.cache = cache;
        if (!image.isBlank() && !image.matches("ghcr\\.io/google/osv-scanner@sha256:[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Use a digest-pinned ghcr.io/google/osv-scanner image");
        }
    }

    boolean enabled() {
        return !image.isBlank() && !cache.isBlank();
    }

    DependencyScan scan(byte[] lockfile) {
        if (lockfile.length == 0 || lockfile.length > MAX_LOCKFILE_BYTES) {
            return DependencyScan.unavailable("invalid_lockfile_size");
        }
        Path input = null;
        Process process = null;
        String name = "sentinel-osv-" + UUID.randomUUID();
        try {
            Path database = Path.of(cache).toRealPath();
            if (!Files.isRegularFile(database.resolve("osv-scalibr/npm/all.zip"))) {
                return DependencyScan.unavailable("advisory_database_missing");
            }
            input = Files.createTempFile("sentinel-osv-", ".json");
            Files.write(input, lockfile);
            if (Files.getFileStore(input).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(input, PosixFilePermissions.fromString("r--r--r--"));
            }
            process = new ProcessBuilder(command(name, input, database))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return collect(process);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return DependencyScan.unavailable("scanner_interrupted");
        } catch (IOException | ExecutionException | IllegalArgumentException failed) {
            return DependencyScan.unavailable("scanner_failed");
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                removeContainer(name);
            }
            if (input != null) {
                try {
                    Files.deleteIfExists(input);
                } catch (IOException ignored) {
                    // No scanner or application credentials are written to this file.
                }
            }
        }
    }

    DependencyScan collect(Process process) throws IOException, ExecutionException, InterruptedException {
        var output = process.getInputStream();
        var capture = new FutureTask<>(() -> output.readNBytes(MAX_OUTPUT_BYTES + 1));
        Thread.startVirtualThread(capture);
        try {
            byte[] data = capture.get(30, TimeUnit.SECONDS);
            if (data.length > MAX_OUTPUT_BYTES) {
                return DependencyScan.unavailable("scanner_output_limit");
            }
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                return DependencyScan.unavailable("scanner_timeout");
            }
            return normalize(process.exitValue(), data);
        } catch (TimeoutException timeout) {
            return DependencyScan.unavailable("scanner_timeout");
        }
    }

    List<String> command(String name, Path input, Path database) {
        if (input.toString().contains(",") || database.toString().contains(",")) {
            throw new IllegalArgumentException("Scanner paths must not contain commas");
        }
        return List.of("docker", "run", "--rm", "--pull=never", "--name", name,
                "--network=none", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                "--pids-limit=64", "--memory=512m", "--cpus=1", "--user=65534:65534",
                "--log-driver=none", "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=64m",
                "--env=OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY=/advisories",
                "--mount=type=bind,src=" + input + ",dst=/package-lock.json,readonly",
                "--mount=type=bind,src=" + database.resolve("osv-scalibr/npm/all.zip")
                        + ",dst=/advisories/osv-scalibr/npm/all.zip,readonly",
                image, "scan", "source", "--offline", "--format=json", "--lockfile=/package-lock.json");
    }

    private static void removeContainer(String name) {
        try {
            var cleanup = new ProcessBuilder("docker", "rm", "-f", name)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            cleanup.onExit();
        } catch (IOException ignored) {
            // Docker may be unavailable during shutdown.
        }
    }

    DependencyScan normalize(int exit, byte[] data) throws IOException {
        if (exit != 0 && exit != 1) {
            return DependencyScan.unavailable(exit == 128 ? "no_supported_packages" : "scanner_failed");
        }
        JsonNode report = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(data);
        if (report == null || !report.path("results").isArray()) {
            return DependencyScan.unavailable("invalid_scanner_output");
        }
        var findings = new LinkedHashSet<Finding>();
        boolean partial = false;
        for (JsonNode result : report.path("results")) {
            if (!result.path("packages").isArray()) {
                partial = true;
                continue;
            }
            for (JsonNode entry : result.path("packages")) {
                JsonNode pkg = entry.path("package");
                JsonNode advisories = entry.path("vulnerabilities");
                if (!pkg.isObject() || (!advisories.isArray() && !advisories.isMissingNode()
                        && !advisories.isNull())) {
                    partial = true;
                    continue;
                }
                String name = pkg.path("name").asText("");
                String version = pkg.path("version").asText("");
                for (JsonNode advisory : advisories) {
                    String id = advisory.path("id").asText("");
                    if (!"npm".equals(pkg.path("ecosystem").asText())
                            || !name.matches("(@[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]{1,214}")
                            || !version.matches("[0-9][A-Za-z0-9.+-]{0,127}")
                            || !id.matches("[A-Z0-9][A-Za-z0-9-]{2,79}")) {
                        partial = true;
                        continue;
                    }
                    if (findings.size() == 250) {
                        return new DependencyScan("partial", "finding_limit", new ArrayList<>(findings));
                    }
                    findings.add(new Finding(name, version, id, fixes(advisory, name)));
                }
            }
        }
        if (partial || (exit == 1 && findings.isEmpty())) {
            return new DependencyScan("partial", "incomplete_scanner_output", List.copyOf(findings));
        }
        return new DependencyScan("scanned", null, List.copyOf(findings));
    }

    private static List<String> fixes(JsonNode advisory, String name) {
        var fixed = new TreeSet<String>();
        for (JsonNode affected : advisory.path("affected")) {
            JsonNode pkg = affected.path("package");
            if (!name.equals(pkg.path("name").asText()) || !"npm".equals(pkg.path("ecosystem").asText())) continue;
            for (JsonNode range : affected.path("ranges")) {
                for (JsonNode event : range.path("events")) {
                    String version = event.path("fixed").asText("");
                    if (version.matches("[0-9][A-Za-z0-9.+-]{0,127}")) fixed.add(version);
                }
            }
        }
        return fixed.stream().limit(20).toList();
    }
}
