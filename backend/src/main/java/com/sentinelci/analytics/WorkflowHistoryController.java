package com.sentinelci.analytics;

import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class WorkflowHistoryController {
    public static final String PATH = "/api/v1/orgs/{orgId}/repos/{repoId}/runs";
    public static final String REPOSITORIES = "/api/v1/repositories";
    public static final String FINDINGS = "/api/v1/orgs/{orgId}/repos/{repoId}/findings";
    public static final String COMPLIANCE = "/api/v1/orgs/{orgId}/repos/{repoId}/compliance";
    public static final String ORGANIZATION_COMPLIANCE = "/api/v1/orgs/{orgId}/compliance";
    public static final String COMPLIANCE_TREND = "/api/v1/orgs/{orgId}/repos/{repoId}/compliance/trend";
    public static final String ALERTS = "/api/v1/orgs/{orgId}/compliance/alerts";
    private final WorkflowHistoryStore store;

    WorkflowHistoryController(WorkflowHistoryStore store) {
        this.store = store;
    }

    @GetMapping(FINDINGS)
    ResponseEntity<List<WorkflowHistoryStore.DependencyFinding>> findings(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        var findings = store.findings(userId, orgId, repoId);
        if (findings == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(findings);
    }

    @GetMapping(REPOSITORIES)
    ResponseEntity<List<WorkflowHistoryStore.ConnectedRepository>> repositories(@AuthenticationPrincipal UUID userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.repositories(userId));
    }

    @GetMapping(PATH)
    ResponseEntity<List<WorkflowHistoryStore.Attempt>> recent(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId, @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String compliance) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (limit < 1 || limit > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Limit must be between 1 and 50");
        }
        if (compliance != null && !List.of("pass", "fail", "incomplete").contains(compliance)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid compliance status");
        }
        var attempts = store.recent(userId, orgId, repoId, limit, compliance);
        if (attempts == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attempts);
    }

    @GetMapping(COMPLIANCE)
    ResponseEntity<WorkflowHistoryStore.ComplianceSummary> compliance(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId) {
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var summary = store.complianceSummary(userId, orgId, repoId);
        if (summary == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(summary);
    }

    @GetMapping(ORGANIZATION_COMPLIANCE)
    ResponseEntity<List<WorkflowHistoryStore.RepositoryCompliance>> organizationCompliance(
            @AuthenticationPrincipal UUID userId, @PathVariable UUID orgId) {
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(store.organizationCompliance(userId, orgId));
    }

    @GetMapping(COMPLIANCE_TREND)
    ResponseEntity<List<WorkflowHistoryStore.ComplianceTrend>> complianceTrend(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId,
            @RequestParam(defaultValue = "30") int days) {
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (days < 1 || days > 365) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Days must be between 1 and 365");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(store.complianceTrend(userId, orgId, repoId, days));
    }

    @GetMapping(ALERTS)
    ResponseEntity<List<WorkflowHistoryStore.ComplianceAlert>> alerts(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @RequestParam(defaultValue = "50") int limit) {
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (limit < 1 || limit > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Limit must be between 1 and 100");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.alerts(userId, orgId, limit));
    }
}
