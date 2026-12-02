package com.sentinelci.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
class GitHubOnboardingClient {
    private final RestClient client;
    private final String clientId;
    private final String clientSecret;
    private final String callback;

    @Autowired
    GitHubOnboardingClient(@Value("${sentinel.github.client-id:}") String clientId,
            @Value("${sentinel.github.client-secret:}") String clientSecret,
            @Value("${sentinel.github.callback-url:}") String callback) {
        this(clientId, clientSecret, callback, createClient());
    }

    GitHubOnboardingClient(String clientId, String clientSecret, String callback, RestClient client) {
        this.client = client;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.callback = callback;
    }

    private static RestClient createClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory).build();
    }

    String clientId() {
        return clientId;
    }

    String callback() {
        return callback;
    }

    void requireConfigured() {
        if (clientId.isBlank() || clientSecret.isBlank() || callback.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "GitHub onboarding is unavailable");
        }
    }

    Connection verifyAndFetch(long installationId, String code, String verifier) {
        try {
            return fetchConnection(installationId, accessToken(code, verifier));
        } catch (RestClientResponseException denied) {
            if (denied.getStatusCode().value() == 404) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "GitHub access could not be verified");
            }
            throw unavailable();
        } catch (RestClientException failed) {
            throw unavailable();
        }
    }

    private String accessToken(String code, String verifier) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("redirect_uri", callback);
        form.add("code", code);
        form.add("code_verifier", verifier);
        JsonNode response = client.post().uri("https://github.com/login/oauth/access_token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON).body(form).retrieve().body(JsonNode.class);
        if (response == null || response.path("access_token").asText().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "GitHub authorization could not be completed");
        }
        return response.path("access_token").asText();
    }

    private Connection fetchConnection(long installationId, String token) {
        JsonNode user = get(token, "/user", Map.of());
        long userId = id(user);
        String listPath = "/user/installations";
        for (int page = 1; page <= 20; page++) {
            JsonNode installations = page(token, listPath, "installations", page);
            for (JsonNode installation : installations) {
                if (id(installation) == installationId) {
                    if (!installation.path("suspended_at").isNull()) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "GitHub installation is unavailable");
                    }
                    JsonNode account = installation.path("account");
                    requireAccountOwner(token, userId, account);
                    return new Connection(userId, id(account), name(account, "login"), installationId,
                            repositories(token, installationId, id(account)));
                }
            }
            if (installations.size() < 100) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "GitHub installation access is required");
            }
        }
        throw unavailable();
    }

    private void requireAccountOwner(String token, long userId, JsonNode account) {
        if ("User".equals(account.path("type").asText()) && id(account) == userId) {
            return;
        }
        if ("Organization".equals(account.path("type").asText())) {
            JsonNode membership = get(token, "/user/memberships/orgs/{org}", Map.of("org", name(account, "login")));
            if ("active".equals(membership.path("state").asText())
                    && "admin".equals(membership.path("role").asText())
                    && id(membership.path("organization")) == id(account)) {
                return;
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "GitHub account ownership is required");
    }

    private List<GrantedRepository> repositories(String token, long installationId, long accountId) {
        var found = new LinkedHashMap<Long, GrantedRepository>();
        for (int page = 1; page <= 20; page++) {
            JsonNode values = page(token, "/user/installations/" + installationId + "/repositories",
                    "repositories", page);
            for (JsonNode repository : values) {
                if (id(repository.path("owner")) != accountId || !repository.path("private").isBoolean()) {
                    throw unavailable();
                }
                long id = id(repository);
                found.put(id, new GrantedRepository(id, name(repository, "full_name"),
                        repository.path("private").booleanValue()));
            }
            if (values.size() < 100) {
                return List.copyOf(found.values());
            }
        }
        throw unavailable();
    }

    private JsonNode page(String token, String path, String field, int page) {
        JsonNode array = get(token, path + "?per_page=100&page={page}", Map.of("page", page)).path(field);
        if (!array.isArray()) {
            throw unavailable();
        }
        return array;
    }

    private JsonNode get(String token, String path, Map<String, ?> values) {
        JsonNode response = client.get().uri("https://api.github.com" + path, values)
                .headers(headers -> headers.setBearerAuth(token))
                .header("X-GitHub-Api-Version", "2026-03-10")
                .accept(MediaType.parseMediaType("application/vnd.github+json")).retrieve().body(JsonNode.class);
        if (response == null || !response.isObject()) {
            throw unavailable();
        }
        return response;
    }

    private static long id(JsonNode object) {
        JsonNode id = object.path("id");
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) {
            throw unavailable();
        }
        return id.longValue();
    }

    private static String name(JsonNode object, String field) {
        String value = object.path(field).asText("");
        if (!object.path(field).isTextual() || value.isBlank() || value.length() > 512) {
            throw unavailable();
        }
        return value;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "GitHub could not complete the request");
    }

    record GrantedRepository(long id, String fullName, boolean privateRepository) {}

    record Connection(long userId, long accountId, String accountLogin, long installationId,
            List<GrantedRepository> repositories) {}
}
