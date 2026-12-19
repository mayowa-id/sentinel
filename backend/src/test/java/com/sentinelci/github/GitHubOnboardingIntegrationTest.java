package com.sentinelci.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sentinelci.github.GitHubOnboardingClient.Connection;
import com.sentinelci.github.GitHubOnboardingClient.GrantedRepository;
import com.sentinelci.analytics.WorkflowHistoryController;
import com.sentinelci.analytics.RepositorySecurityPolicyController;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class GitHubOnboardingIntegrationTest {
    private static final long INSTALLATION = 15001;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoBean
    private GitHubOnboardingClient github;

    @BeforeEach
    void configureGitHub() {
        when(github.clientId()).thenReturn("fixture-client");
        when(github.callback()).thenReturn("http://localhost:8080/api/v1/github/callback");
    }

    @Test
    void connectsWorkspaceAndUpdatesGrantsOnResync() throws Exception {
        when(github.verifyAndFetch(eq(INSTALLATION), eq("code"), anyString()))
                .thenReturn(connection(List.of(new GrantedRepository(101, "sample/api", true))))
                .thenReturn(connection(List.of(new GrantedRepository(102, "sample/web", false))));
        var first = start();
        complete(first).andExpect(status().isOk())
                .andExpect(jsonPath("$.account").value("sample"))
                .andExpect(jsonPath("$.repositoryCount").value(1));
        complete(first).andExpect(status().isBadRequest());
        complete(start()).andExpect(status().isOk());

        assertThat(jdbc.queryForList("""
                select r.github_full_name from repository r join github_installation i on i.id = r.installation_id
                where i.github_installation_id = ? and r.github_accessible order by r.github_full_name
                """, String.class, INSTALLATION)).containsExactly("sample/web");
        assertThat(jdbc.queryForObject("""
                select count(*) from organization o join membership m on o.id = m.organization_id
                where o.github_account_id = 1234 and m.role = 'owner'
                """, Long.class)).isEqualTo(1L);
    }

    @Test
    void rejectsCallbackFromAnotherSessionBeforeExchangingCode() throws Exception {
        var pending = start();
        mvc.perform(get(GitHubOnboardingController.CALLBACK).param("code", "code")
                .param("state", pending.state())).andExpect(status().isBadRequest());
        verify(github, never()).verifyAndFetch(eq(INSTALLATION), anyString(), anyString());
    }

    @Test
    void deniedInstallationDoesNotCreateAWorkspace() throws Exception {
        when(github.verifyAndFetch(eq(INSTALLATION), anyString(), anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        complete(start()).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from github_installation where github_installation_id = ?",
                Long.class, INSTALLATION)).isZero();
    }

    @Test
    void onboardingSessionReadsOnlyItsRepositoryHistory() throws Exception {
        when(github.verifyAndFetch(eq(INSTALLATION), eq("code"), anyString()))
                .thenReturn(connection(List.of(new GrantedRepository(101, "sample/api", true))));
        var pending = start();
        complete(pending).andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].fullName").value("sample/api"));
        UUID workspace = jdbc.queryForObject("select id from organization where github_account_id = 1234", UUID.class);
        UUID repo = jdbc.queryForObject("select id from repository where organization_id = ?", UUID.class, workspace);

        mvc.perform(get(WorkflowHistoryController.PATH, workspace, repo)).andExpect(status().isUnauthorized());
        mvc.perform(get(WorkflowHistoryController.FINDINGS, workspace, repo)).andExpect(status().isUnauthorized());
        mvc.perform(get(WorkflowHistoryController.FINDINGS, workspace, repo).session(pending.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(WorkflowHistoryController.REPOSITORIES)).andExpect(status().isUnauthorized());
        mvc.perform(get(WorkflowHistoryController.REPOSITORIES).session(pending.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(repo.toString()))
                .andExpect(jsonPath("$[0].organizationId").value(workspace.toString()));
        mvc.perform(get(WorkflowHistoryController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        UUID first = addAttempt(repo, 1, "2026-12-02T12:00:00Z");
        UUID rerun = addAttempt(repo, 2, "2026-12-02T12:03:00Z");
        addJob(first, "2026-12-02T12:00:00Z", "2026-12-02T12:00:05Z");
        addJob(rerun, "2026-12-02T12:03:00Z", null);
        jdbc.update("update workflow_run_attempt set critical_path = cast(? as jsonb) where id = ?", """
                {"status":"available","durationMs":5000,"jobs":[{"id":"ci","name":"CI","durationMs":5000}]}
                """, first);
        mvc.perform(get(WorkflowHistoryController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].githubRunId").value(500))
                .andExpect(jsonPath("$[0].attempt").value(2))
                .andExpect(jsonPath("$[0].jobs[0].durationMs").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$[1].githubRunId").value(500))
                .andExpect(jsonPath("$[1].attempt").value(1))
                .andExpect(jsonPath("$[1].jobs[0].durationMs").value(5000))
                .andExpect(jsonPath("$[0].recommendation").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$[1].recommendation.kind").value("profile_critical_path_job"))
                .andExpect(jsonPath("$[1].recommendation.observedJobDurationMs").value(5000));
        mvc.perform(get(WorkflowHistoryController.PATH, workspace, repo).session(pending.session())
                .param("limit", "1")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        jdbc.update("delete from membership where organization_id = ?", workspace);
        mvc.perform(get(WorkflowHistoryController.FINDINGS, workspace, repo).session(pending.session()))
                .andExpect(status().isNotFound());
        mvc.perform(get(WorkflowHistoryController.REPOSITORIES).session(pending.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(WorkflowHistoryController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isNotFound());
    }

    @Test
    void policyEndpointEnforcesWorkspaceMembership() throws Exception {
        when(github.verifyAndFetch(eq(INSTALLATION), eq("code"), anyString()))
                .thenReturn(connection(List.of(new GrantedRepository(101, "sample/api", true))));
        var pending = start();
        complete(pending).andExpect(status().isOk());
        UUID workspace = jdbc.queryForObject("select id from organization where github_account_id = 1234", UUID.class);
        UUID repo = jdbc.queryForObject("select id from repository where organization_id = ?", UUID.class, workspace);
        mvc.perform(get(RepositorySecurityPolicyController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isOk());
        mvc.perform(put(RepositorySecurityPolicyController.PATH, workspace, repo).with(csrf()).session(pending.session())
                .contentType("application/json")
                .content("{\"requireWorkflowAudit\":true,\"requireDependencyScan\":false,"
                        + "\"failOnWorkflowFindings\":true,\"failOnDependencyFindings\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requireDependencyScan").value(false));
        mvc.perform(get(RepositorySecurityPolicyController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.failOnDependencyFindings").value(false));
        jdbc.update("delete from membership where organization_id = ?", workspace);
        mvc.perform(get(RepositorySecurityPolicyController.PATH, workspace, repo).session(pending.session()))
                .andExpect(status().isNotFound());
    }

    private UUID addAttempt(UUID repository, int attempt, String started) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into workflow_run_attempt (id, repository_id, github_run_id, attempt, github_workflow_id,
                    head_sha, event, status, conclusion, started_at)
                values (?, ?, 500, ?, 90, 'fixture', 'push', 'completed', 'success', cast(? as timestamptz))
                """, id, repository, attempt, started);
        return id;
    }

    private void addJob(UUID attempt, String started, String completed) {
        jdbc.update("""
                insert into workflow_run_job (id, attempt_id, github_job_id, name, status, started_at, completed_at)
                values (?, ?, 11, 'CI', 'completed', cast(? as timestamptz), cast(? as timestamptz))
                """, UUID.randomUUID(), attempt, started, completed);
    }

    private Pending start() throws Exception {
        var result = mvc.perform(get(GitHubOnboardingController.START)
                .param("installationId", Long.toString(INSTALLATION))).andExpect(status().isFound()).andReturn();
        var url = UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl()).build();
        assertThat(url.getHost()).isEqualTo("github.com");
        assertThat(url.getQueryParams().getFirst("code_challenge_method")).isEqualTo("S256");
        return new Pending((MockHttpSession) result.getRequest().getSession(false),
                url.getQueryParams().getFirst("state"));
    }

    private ResultActions complete(Pending pending) throws Exception {
        return mvc.perform(get(GitHubOnboardingController.CALLBACK).session(pending.session())
                .param("code", "code").param("state", pending.state()));
    }

    private static Connection connection(List<GrantedRepository> repositories) {
        return new Connection(1234, 1234, "sample", INSTALLATION, repositories);
    }

    private record Pending(MockHttpSession session, String state) {}
}
