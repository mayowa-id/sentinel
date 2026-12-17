package com.sentinelci.analytics;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
 public class RepositorySecurityPolicyController {
    public static final String PATH = "/api/v1/orgs/{orgId}/repos/{repoId}/policy";
    private final RepositorySecurityPolicyStore store;

    RepositorySecurityPolicyController(RepositorySecurityPolicyStore store) { this.store = store; }

    @GetMapping(PATH)
    ResponseEntity<RepositorySecurityPolicy> get(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId) {
        requireUser(userId);
        var policy = store.get(userId, orgId, repoId);
        if (policy == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(policy);
    }

    @PutMapping(PATH)
    ResponseEntity<RepositorySecurityPolicy> save(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID orgId, @PathVariable UUID repoId, @RequestBody RepositorySecurityPolicy policy) {
        requireUser(userId);
        if (policy == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (!store.save(userId, orgId, repoId, policy)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(policy);
    }

    private static void requireUser(UUID userId) { if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED); }
}
