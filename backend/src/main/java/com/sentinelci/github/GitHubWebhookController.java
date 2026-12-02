package com.sentinelci.github;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GitHubWebhookController {
    public static final String PATH = "/api/v1/webhooks/github";
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final String HMAC = "HmacSHA256";
    private static final String SIGNATURE_PREFIX = "sha256=";

    private final ObjectMapper json;
    private final GitHubWebhookInbox inbox;
    private final byte[] secret;

    GitHubWebhookController(ObjectMapper json, GitHubWebhookInbox inbox,
            @Value("${sentinel.github.webhook-secret:}") String secret) {
        this.json = json;
        this.inbox = inbox;
        this.secret = secret.isBlank() ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(PATH)
    ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        if (secret.length == 0) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        if (!hasValidSignature(request.getHeader("X-Hub-Signature-256"), body)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!"workflow_run".equals(request.getHeader("X-GitHub-Event"))) {
            return ResponseEntity.noContent().build();
        }

        UUID deliveryId;
        JsonNode event;
        try {
            String id = request.getHeader("X-GitHub-Delivery");
            if (id == null || id.length() != 36) {
                return ResponseEntity.badRequest().build();
            }
            deliveryId = UUID.fromString(id);
            event = json.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(body);
        } catch (IllegalArgumentException | IOException malformed) {
            return ResponseEntity.badRequest().build();
        }
        if (event == null || !event.isObject() || !event.path("action").isTextual()) {
            return ResponseEntity.badRequest().build();
        }
        if (!"completed".equals(event.path("action").textValue())) {
            return ResponseEntity.noContent().build();
        }

        long installationId = positiveId(event.path("installation").path("id"));
        long repositoryId = positiveId(event.path("repository").path("id"));
        JsonNode run = event.path("workflow_run");
        long runId = positiveId(run.path("id"));
        long attempt = positiveId(run.path("run_attempt"));
        if (installationId == 0 || repositoryId == 0 || runId == 0
                || attempt == 0 || attempt > Integer.MAX_VALUE) {
            return ResponseEntity.badRequest().build();
        }

        boolean inserted = inbox.enqueue(deliveryId, installationId, repositoryId, runId, (int) attempt);
        return inserted ? ResponseEntity.accepted().build() : ResponseEntity.noContent().build();
    }

    private static long positiveId(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0
                ? value.longValue() : 0;
    }

    private boolean hasValidSignature(String signature, byte[] body) {
        if (signature == null || signature.length() != SIGNATURE_PREFIX.length() + 64
                || !signature.startsWith(SIGNATURE_PREFIX)) {
            return false;
        }
        byte[] received;
        try {
            received = HexFormat.of().parseHex(signature, SIGNATURE_PREFIX.length(), signature.length());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return MessageDigest.isEqual(mac.doFinal(body), received);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Could not initialize webhook signature verification", unavailable);
        }
    }
}
