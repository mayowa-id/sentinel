package com.sentinelci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sentinelci.github.GitHubWebhookController;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "sentinel.github.webhook-secret=fixture-secret")
@AutoConfigureMockMvc
@Transactional
class GitHubWebhookIntegrationTest {
    private static final String BODY = """
            {"action":"completed","installation":{"id":11},"repository":{"id":22},
            "workflow_run":{"id":33,"run_attempt":2}}
            """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void completedDeliveryQueuesExactlyOneJobOnReplay() throws Exception {
        var id = UUID.randomUUID();
        send(id, BODY, signature(BODY)).andExpect(status().isAccepted());
        send(id, BODY, signature(BODY)).andExpect(status().isNoContent());

        assertThat(jdbc.queryForMap("""
                select github_installation_id, github_repository_id, github_run_id, run_attempt
                from github_webhook_delivery where delivery_id = ?
                """, id)).containsEntry("github_installation_id", 11L)
                .containsEntry("github_repository_id", 22L)
                .containsEntry("github_run_id", 33L)
                .containsEntry("run_attempt", 2);
        assertThat(jobCount(id)).isEqualTo(1L);
    }

    @Test
    void changeToSignedWhitespaceWritesNothing() throws Exception {
        var id = UUID.randomUUID();
        send(id, BODY.stripTrailing(), signature(BODY)).andExpect(status().isUnauthorized());
        assertNoWrites(id);
    }

    @Test
    void missingAttemptWritesNothing() throws Exception {
        var id = UUID.randomUUID();
        var incomplete = BODY.replace(",\"run_attempt\":2", "");
        send(id, incomplete, signature(incomplete)).andExpect(status().isBadRequest());
        assertNoWrites(id);
    }

    @Test
    void noncompletedRunDoesNotEnqueueWork() throws Exception {
        var id = UUID.randomUUID();
        var queued = BODY.replace("completed", "requested");
        send(id, queued, signature(queued)).andExpect(status().isNoContent());
        assertNoWrites(id);
    }

    @Test
    void oversizedPayloadIsRejectedWithoutWrites() throws Exception {
        var id = UUID.randomUUID();
        var oversized = " ".repeat(1024 * 1024 + 1);
        send(id, oversized, signature(oversized)).andExpect(status().isPayloadTooLarge());
        assertNoWrites(id);
    }

    private ResultActions send(UUID id, String body, String signature) throws Exception {
        return mvc.perform(post(GitHubWebhookController.PATH)
                .contentType("application/json")
                .header("X-GitHub-Event", "workflow_run")
                .header("X-GitHub-Delivery", id.toString())
                .header("X-Hub-Signature-256", signature)
                .content(body));
    }

    private static String signature(String body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("fixture-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private void assertNoWrites(UUID id) {
        assertThat(jdbc.queryForObject("select count(*) from github_webhook_delivery where delivery_id = ?",
                Long.class, id)).isZero();
        assertThat(jobCount(id)).isZero();
    }

    private Long jobCount(UUID id) {
        return jdbc.queryForObject("select count(*) from github_workflow_ingestion_job where delivery_id = ?",
                Long.class, id);
    }
}
