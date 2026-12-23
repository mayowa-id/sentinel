package com.sentinelci.identity;

import com.sentinelci.analytics.WorkflowHistoryController;
import com.sentinelci.analytics.RepositorySecurityPolicyController;
import com.sentinelci.github.GitHubOnboardingController;
import com.sentinelci.github.GitHubWebhookController;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.http.HttpMethod;

@Configuration
class SecurityConfiguration {
    @Bean
    SecurityContextRepository browserSessions() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http, SecurityContextRepository sessions) throws Exception {
        var webhook = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, GitHubWebhookController.PATH);
        var paths = PathPatternRequestMatcher.withDefaults();
        var analytics = new OrRequestMatcher(paths.matcher(HttpMethod.GET, WorkflowHistoryController.PATH),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.REPOSITORIES),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.FINDINGS),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.COMPLIANCE),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.ORGANIZATION_COMPLIANCE),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.COMPLIANCE_TREND),
                paths.matcher(HttpMethod.GET, WorkflowHistoryController.ALERTS),
                paths.matcher(HttpMethod.GET, RepositorySecurityPolicyController.PATH),
                paths.matcher(HttpMethod.PUT, RepositorySecurityPolicyController.PATH));
        return http
                .securityContext(context -> context.securityContextRepository(sessions))
                .csrf(csrf -> csrf.ignoringRequestMatchers(webhook))
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, denied) ->
                        response.sendError(analytics.matches(request)
                                ? HttpStatus.UNAUTHORIZED.value() : HttpStatus.FORBIDDEN.value())))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class)).permitAll()
                        .requestMatchers(webhook).permitAll()
                        .requestMatchers(HttpMethod.GET, GitHubOnboardingController.START,
                                GitHubOnboardingController.CALLBACK).permitAll()
                        .requestMatchers(analytics).authenticated()
                        .anyRequest().denyAll())
                .build();
    }
}
