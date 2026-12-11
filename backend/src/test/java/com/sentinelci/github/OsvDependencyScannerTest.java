package com.sentinelci.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class OsvDependencyScannerTest {
    private final OsvDependencyScanner scanner = new OsvDependencyScanner(new ObjectMapper(),
            "ghcr.io/google/osv-scanner@sha256:" + "f".repeat(64), "cache");

    @Test
    void normalizesOnlyAllowedAdvisoryFields() throws Exception {
        var scan = scanner.normalize(1, bytes("""
                {"results":[{"packages":[{"package":{"name":"@sample/tool","version":"1.0.0","ecosystem":"npm"},
                  "vulnerabilities":[{"id":"GHSA-abcd-1234-5678","details":"not included",
                    "affected":[{"package":{"name":"@sample/tool","ecosystem":"npm"},
                    "ranges":[{"events":[{"fixed":"1.2.0"}]}]}]}]}]}]}
                """));
        assertThat(scan.status()).isEqualTo("scanned");
        assertThat(scan.findings()).singleElement().satisfies(finding -> {
            assertThat(finding.packageName()).isEqualTo("@sample/tool");
            assertThat(finding.advisoryId()).isEqualTo("GHSA-abcd-1234-5678");
            assertThat(finding.fixedVersions()).containsExactly("1.2.0");
        });
    }

    @Test
    void distinguishesCleanFailureAndIncompleteResults() throws Exception {
        byte[] empty = bytes("{\"results\":[]}");
        assertThat(scanner.normalize(0, empty).status()).isEqualTo("scanned");
        assertThat(scanner.normalize(1, empty).status()).isEqualTo("partial");
        assertThat(scanner.normalize(127, empty).reason()).isEqualTo("scanner_failed");
        assertThat(scanner.normalize(128, empty).reason()).isEqualTo("no_supported_packages");
        assertThat(scanner.normalize(0, bytes("""
                {"results":[{"packages":[{"package":{},"vulnerabilities":{"id":"invalid-shape"}}]}]}
                """)).status()).isEqualTo("partial");
    }

    @Test
    void reportsTimeoutWhenScannerDoesNotExitAfterClosingOutput() throws Exception {
        Process process = mock(Process.class);
        when(process.getInputStream()).thenReturn(InputStream.nullInputStream());
        when(process.waitFor(2, TimeUnit.SECONDS)).thenReturn(false);
        assertThat(scanner.collect(process).reason()).isEqualTo("scanner_timeout");
    }

    @Test
    void isolatesImageWithBoundedResourcesAndReadOnlyInputs() {
        assertThat(scanner.command("test", Path.of("fixture"), Path.of("cache"))).contains(
                "--pull=never", "--network=none", "--cap-drop=ALL", "--read-only", "--user=65534:65534",
                "--memory=512m", "--pids-limit=64", "--log-driver=none", "--offline",
                "--mount=type=bind,src=fixture,dst=/package-lock.json,readonly");
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
