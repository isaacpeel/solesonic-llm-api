package com.solesonic.service.google;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.exception.google.GoogleTokenException;
import com.solesonic.model.google.broker.GoogleTokenExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.UUID;

import static com.solesonic.config.google.GoogleConstants.GMAIL_READER_WEB_CLIENT;

/**
 * Reads a user's Gmail while they are away, on the grant they gave when they connected Google. The MCP server's Gmail tools need
 * the user's own token, which a scheduled run doesn't have. Read only.
 */
@Component
public class GmailReader {
    private static final Logger log = LoggerFactory.getLogger(GmailReader.class);

    private static final String MESSAGES = "/gmail/v1/users/me/messages";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final WebClient webClient;
    private final GoogleTokenBrokerService googleTokenBrokerService;

    public GmailReader(@Qualifier(GMAIL_READER_WEB_CLIENT) WebClient webClient, GoogleTokenBrokerService googleTokenBrokerService) {
        this.webClient = webClient;
        this.googleTokenBrokerService = googleTokenBrokerService;
    }

    /** @param received null when Gmail gave no time */
    public record Email(String id, String subject, String from, Instant received, String text) {
    }

    /**
     * Messages that match a Gmail search, newest first, each with Gmail's snippet as its text.
     *
     * @throws GoogleTokenException when the user has to connect Google again, or Google can't be reached for a token
     */
    public List<Email> search(UUID userId, String query, int maxResults) {
        String token = token(userId);

        MessageList found = get(token, uri -> uri.path(MESSAGES)
                .queryParam("maxResults", maxResults)
                .queryParam("q", "{query}")
                .build(Map.of("query", query)), MessageList.class);

        if (found == null || found.messages() == null) {
            return List.of();
        }

        List<Email> emails = new ArrayList<>();

        for (Message match : found.messages()) {
            Message message = get(token, uri -> uri.path(MESSAGES + "/{id}")
                    .queryParam("format", "metadata")
                    .queryParam("metadataHeaders", "Subject", "From")
                    .build(match.id()), Message.class);

            if (message != null) {
                emails.add(email(message, message.snippet()));
            }
        }

        log.info("Read {} email summaries for user {}", emails.size(), userId);

        return emails;
    }

    /** One message with its whole text: the plain part, else the HTML one, else the snippet. */
    public Email read(UUID userId, String messageId) {
        Message message = get(token(userId), uri -> uri.path(MESSAGES + "/{id}").queryParam("format", "full").build(messageId), Message.class);

        if (message == null) {
            throw new IllegalStateException("Gmail returned no message");
        }

        String text = text(message.payload(), "text/plain");

        if (text == null) {
            text = text(message.payload(), "text/html");
        }

        return email(message, text == null ? message.snippet() : text);
    }

    private String token(UUID userId) {
        return googleTokenBrokerService.mintToken(new GoogleTokenExchange(userId)).accessToken();
    }

    private <T> T get(String token, Function<UriBuilder, URI> uri, Class<T> type) {
        return webClient.get()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()
                .bodyToMono(type)
                .block(TIMEOUT);
    }

    private static Email email(Message message, String text) {
        Instant received = message.internalDate() == null ? null : Instant.ofEpochMilli(message.internalDate());

        return new Email(message.id(), header(message, "Subject", "(no subject)"), header(message, "From", "(unknown sender)"), received, text);
    }

    private static String header(Message message, String name, String fallback) {
        if (message.payload() == null || message.payload().headers() == null) {
            return fallback;
        }

        return message.payload().headers().stream()
                .filter(header -> name.equalsIgnoreCase(header.name()) && header.value() != null && !header.value().isBlank())
                .map(Header::value)
                .findFirst()
                .orElse(fallback);
    }

    /** The first part of this type, depth first; null when there is none. */
    private static String text(Part part, String mimeType) {
        if (part == null) {
            return null;
        }

        if (mimeType.equalsIgnoreCase(part.mimeType()) && part.body() != null && part.body().data() != null) {
            return new String(Base64.getUrlDecoder().decode(part.body().data()), StandardCharsets.UTF_8);
        }

        if (part.parts() == null) {
            return null;
        }

        for (Part child : part.parts()) {
            String text = text(child, mimeType);

            if (text != null) {
                return text;
            }
        }

        return null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MessageList(List<Message> messages) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Message(String id, String snippet, Long internalDate, Part payload) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Part(String mimeType, List<Header> headers, Body body, List<Part> parts) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Header(String name, String value) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Body(String data) {
    }
}
