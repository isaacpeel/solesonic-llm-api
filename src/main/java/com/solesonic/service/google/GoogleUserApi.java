package com.solesonic.service.google;

import com.solesonic.exception.google.GoogleTokenException;
import com.solesonic.model.google.broker.GoogleTokenExchange;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import static com.solesonic.config.google.GoogleConstants.GOOGLE_USER_API_WEB_CLIENT;

/** Calls a Google API as a named user, on the grant they gave, whether or not they are signed in now. */
@Component
public class GoogleUserApi {
    private static final Logger log = LoggerFactory.getLogger(GoogleUserApi.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final String RECONNECT = "Google refused access. Tell the user to reconnect Google in Settings, under Connections, and to "
            + "leave the calendar and tasks permissions ticked.";

    private final WebClient webClient;
    private final GoogleTokenBrokerService googleTokenBrokerService;

    public GoogleUserApi(@Qualifier(GOOGLE_USER_API_WEB_CLIENT) WebClient webClient, GoogleTokenBrokerService googleTokenBrokerService) {
        this.webClient = webClient;
        this.googleTokenBrokerService = googleTokenBrokerService;
    }

    /** @return null when Google answers with no body, as it does to a removal */
    public <T> @Nullable T call(UUID userId, HttpMethod method, URI uri, @Nullable Object body, Class<T> type) {
        String token = googleTokenBrokerService.mintToken(new GoogleTokenExchange(userId)).accessToken();
        WebClient.RequestBodySpec request = webClient.method(method).uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);

        return (body == null ? request : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body))
                .retrieve()
                .bodyToMono(type)
                .block(TIMEOUT);
    }

    /** Runs a tool's work, and turns a failure at Google into a sentence the model can act on. */
    public static String explained(String tool, Supplier<String> work) {
        try {
            return work.get();
        } catch (GoogleTokenException exception) {
            log.warn("{} had no Google token ({})", tool, exception.isRetriable() ? "retriable" : "reconnect");

            return exception.isRetriable() ? "Google can't be reached now. Nothing was done; say so and suggest trying again shortly." : RECONNECT;
        } catch (WebClientResponseException exception) {
            log.warn("Google answered {} to {}", exception.getStatusCode().value(), tool);

            return switch (exception.getStatusCode().value()) {
                case 401, 403 -> RECONNECT;
                case 404, 410 -> "There is nothing with that id any more. Nothing was done.";
                case 400 -> "Google refused the values. Nothing was done; check the times and ids.";
                default -> "Google couldn't do that now. Nothing was done, as far as Google says; suggest trying again shortly.";
            };
        } catch (IllegalArgumentException exception) {
            return "Nothing was done: " + exception.getMessage();
        } catch (RuntimeException exception) {
            log.warn("{} failed ({})", tool, exception.getClass().getSimpleName());

            return "That didn't work, and it isn't certain whether anything was done. Say so.";
        }
    }
}
