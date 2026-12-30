package com.solesonic.config.github;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

/**
 * The two GitHub clients: one for the OAuth endpoints, one for the REST API. Neither has an error filter, since what
 * a failure means depends on the call ({@code GithubOauthClient}).
 */
@Configuration
public class GithubClientConfig {
    public static final String GITHUB_OAUTH_WEB_CLIENT = "githubOauthWebClient";
    public static final String GITHUB_API_WEB_CLIENT = "githubApiWebClient";

    @Bean
    @Qualifier(GITHUB_OAUTH_WEB_CLIENT)
    public WebClient githubOauthWebClient(@Value("${github.oauth.base-uri}") String baseUri) {
        return WebClient.builder()
                .baseUrl(baseUri)
                .defaultHeaders(headers -> headers.setAccept(List.of(MediaType.APPLICATION_JSON)))
                .build();
    }

    @Bean
    @Qualifier(GITHUB_API_WEB_CLIENT)
    public WebClient githubApiWebClient(@Value("${github.api.uri}") String baseUri) {
        return WebClient.builder()
                .baseUrl(baseUri)
                .defaultHeaders(headers -> headers.setAccept(List.of(MediaType.valueOf("application/vnd.github+json"))))
                .defaultHeader("X-GitHub-Api-Version", "2026-03-10")
                .build();
    }
}
