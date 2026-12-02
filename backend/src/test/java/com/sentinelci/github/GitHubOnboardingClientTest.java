package com.sentinelci.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

class GitHubOnboardingClientTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GitHubOnboardingClient client = new GitHubOnboardingClient("fixture", "secret",
            "http://localhost:8080/api/v1/github/callback", builder.build());

    @Test
    void synchronizesOnlyRepositoriesReturnedForVerifiedInstallation() {
        tokenAndUser();
        github("/user/installations?per_page=100&page=1", """
                {"installations":[{"id":16,"suspended_at":null,
                "account":{"id":5,"type":"User","login":"sample"}}]}
                """);
        github("/user/installations/16/repositories?per_page=100&page=1", """
                {"repositories":[{"id":101,"owner":{"id":5},"full_name":"sample/api","private":true}]}
                """);
        var result = client.verifyAndFetch(16, "code", "verifier");
        assertThat(result.accountId()).isEqualTo(5);
        assertThat(result.repositories())
                .containsExactly(new GitHubOnboardingClient.GrantedRepository(101, "sample/api", true));
        server.verify();
    }

    @Test
    void ordinaryOrganizationMemberCannotBindInstallation() {
        tokenAndUser();
        github("/user/installations?per_page=100&page=1", """
                {"installations":[{"id":16,"suspended_at":null,
                "account":{"id":6,"type":"Organization","login":"sample-team"}}]}
                """);
        github("/user/memberships/orgs/sample-team", """
                {"state":"active","role":"member","organization":{"id":6}}
                """);
        assertThatThrownBy(() -> client.verifyAndFetch(16, "code", "verifier"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        server.verify();
    }

    private void tokenAndUser() {
        server.expect(requestTo("https://github.com/login/oauth/access_token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"fixture-token\"}", MediaType.APPLICATION_JSON));
        github("/user", "{\"id\":5}");
    }

    private void github(String path, String body) {
        server.expect(requestTo("https://api.github.com" + path))
                .andExpect(header("Authorization", "Bearer fixture-token"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }
}
