package com.sentinelci.github;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class GitHubWebhookInbox {
    private final JdbcTemplate jdbc;

    GitHubWebhookInbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public boolean enqueue(UUID deliveryId, long installationId, long repositoryId, long runId, int attempt) {
        int inserted = jdbc.update("""
                insert into github_webhook_delivery
                    (delivery_id, github_installation_id, github_repository_id, github_run_id, run_attempt)
                values (?, ?, ?, ?, ?)
                on conflict (delivery_id) do nothing
                """, deliveryId, installationId, repositoryId, runId, attempt);
        if (inserted == 0) {
            return false;
        }
        jdbc.update("insert into github_workflow_ingestion_job (delivery_id) values (?)", deliveryId);
        return true;
    }
}
