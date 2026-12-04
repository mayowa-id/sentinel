package com.sentinelci.github;

import com.sentinelci.github.GitHubOnboardingClient.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class GitHubOnboardingStore {
    private final JdbcTemplate jdbc;

    GitHubOnboardingStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Workspace connect(Connection connection) {
        UUID userId = jdbc.queryForObject("""
                insert into user_account (id, github_user_id) values (?, ?)
                on conflict (github_user_id) do update set github_user_id = excluded.github_user_id
                returning id
                """, UUID.class, UUID.randomUUID(), connection.userId());
        UUID organizationId = jdbc.queryForObject("""
                insert into organization (id, name, github_account_id) values (?, ?, ?)
                on conflict (github_account_id) do update set name = excluded.name
                returning id
                """, UUID.class, UUID.randomUUID(), connection.accountLogin(), connection.accountId());
        jdbc.update("""
                insert into membership (organization_id, user_id, role) values (?, ?, 'owner')
                on conflict (organization_id, user_id) do update set role = excluded.role
                """, organizationId, userId);

        UUID installationId = jdbc.query("""
                insert into github_installation (id, organization_id, github_installation_id)
                values (?, ?, ?)
                on conflict (github_installation_id) do update
                set github_installation_id = excluded.github_installation_id
                where github_installation.organization_id = excluded.organization_id
                returning id
                """, rows -> rows.next() ? rows.getObject(1, UUID.class) : null,
                UUID.randomUUID(), organizationId, connection.installationId());
        if (installationId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "GitHub installation is already bound");
        }

        jdbc.update("update repository set github_accessible = false where installation_id = ?", installationId);
        var repositories = new ArrayList<ConnectedRepository>();
        for (var repository : connection.repositories()) {
            UUID repositoryId = jdbc.queryForObject("""
                    insert into repository (id, organization_id, installation_id, github_repository_id,
                        github_full_name, github_private, github_accessible)
                    values (?, ?, ?, ?, ?, ?, true)
                    on conflict (installation_id, github_repository_id) do update
                    set github_full_name = excluded.github_full_name, github_private = excluded.github_private,
                        github_accessible = true
                    returning id
                    """, UUID.class, UUID.randomUUID(), organizationId, installationId, repository.id(),
                    repository.fullName(), repository.privateRepository());
            repositories.add(new ConnectedRepository(repositoryId, repository.fullName()));
        }
        return new Workspace(userId, organizationId, List.copyOf(repositories));
    }

    record Workspace(UUID userId, UUID organizationId, List<ConnectedRepository> repositories) {}

    record ConnectedRepository(UUID id, String fullName) {}
}
