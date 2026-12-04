package com.sentinelci.github;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
public class GitHubOnboardingController {
    public static final String START = "/api/v1/github/onboarding";
    public static final String CALLBACK = "/api/v1/github/callback";
    private static final String PENDING = GitHubOnboardingController.class.getName() + ".pending";
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final GitHubOnboardingClient github;
    private final GitHubOnboardingStore store;
    private final SecurityContextRepository sessions;

    GitHubOnboardingController(GitHubOnboardingClient github, GitHubOnboardingStore store,
            SecurityContextRepository sessions) {
        this.github = github;
        this.store = store;
        this.sessions = sessions;
    }

    @GetMapping(START)
    ResponseEntity<Void> start(@RequestParam long installationId, HttpServletRequest request) {
        github.requireConfigured();
        if (installationId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A positive installation ID is required");
        }
        var pending = new Pending(installationId, nonce(), nonce(), Instant.now().plus(LIFETIME),
                new AtomicBoolean());
        request.getSession().setAttribute(PENDING, pending);
        URI authorization = UriComponentsBuilder.fromUriString("https://github.com/login/oauth/authorize")
                .queryParam("client_id", "{clientId}")
                .queryParam("redirect_uri", "{callback}")
                .queryParam("state", pending.state())
                .queryParam("code_challenge", challenge(pending.verifier()))
                .queryParam("code_challenge_method", "S256")
                .encode().buildAndExpand(github.clientId(), github.callback()).toUri();
        return ResponseEntity.status(HttpStatus.FOUND).location(authorization)
                .cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping(CALLBACK)
    ResponseEntity<ConnectedWorkspace> complete(@RequestParam String code, @RequestParam String state,
            HttpServletRequest request, HttpServletResponse response) {
        github.requireConfigured();
        HttpSession session = request.getSession(false);
        if (session == null || code.isBlank() || code.length() > 512 || state.length() != 43) {
            throw invalidState();
        }
        if (!(session.getAttribute(PENDING) instanceof Pending pending)
                || !pending.expiresAt().isAfter(Instant.now())
                || !MessageDigest.isEqual(pending.state().getBytes(StandardCharsets.US_ASCII),
                        state.getBytes(StandardCharsets.US_ASCII))
                || !pending.used().compareAndSet(false, true)) {
            throw invalidState();
        }

        var connection = github.verifyAndFetch(pending.installationId(), code, pending.verifier());
        var workspace = store.connect(connection);
        request.changeSessionId();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                workspace.userId(), null, List.of()));
        sessions.saveContext(context, request, response);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ConnectedWorkspace(workspace.organizationId(), connection.accountLogin(),
                        workspace.repositories().size(), workspace.repositories()));
    }

    private static String nonce() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static ResponseStatusException invalidState() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "GitHub authorization state is invalid");
    }

    private record Pending(long installationId, String state, String verifier, Instant expiresAt,
            AtomicBoolean used) {}

    record ConnectedWorkspace(UUID organizationId, String account, int repositoryCount,
            List<GitHubOnboardingStore.ConnectedRepository> repositories) {}
}
