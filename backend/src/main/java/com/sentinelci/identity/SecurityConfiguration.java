package com.sentinelci.identity;

import com.sentinelci.github.GitHubOnboardingController;
import com.sentinelci.github.GitHubWebhookController;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.http.HttpMethod;

@Configuration
class SecurityConfiguration {
    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http) throws Exception {
        var webhook = PathPatternRequestMatcher.withDefaults()
                .matcher(HttpMethod.POST, GitHubWebhookController.PATH);
        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers(webhook))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class)).permitAll()
                        .requestMatchers(webhook).permitAll()
                        .requestMatchers(HttpMethod.GET, GitHubOnboardingController.START,
                                GitHubOnboardingController.CALLBACK).permitAll()
                        .anyRequest().denyAll())
                .build();
    }
}
