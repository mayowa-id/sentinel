package com.sentinelci.analytics;

import java.util.List;

public record DependencyScan(String status, String reason, List<Finding> findings) {
    public static DependencyScan unavailable(String reason) {
        return new DependencyScan("unavailable", reason, List.of());
    }

    public record Finding(String packageName, String version, String advisoryId, List<String> fixedVersions) {}
}
