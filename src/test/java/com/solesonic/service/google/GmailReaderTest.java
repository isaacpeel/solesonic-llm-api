package com.solesonic.service.google;

import com.solesonic.model.google.broker.GoogleTokenExchange;
import com.solesonic.model.google.broker.GoogleTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GmailReaderTest {
    private static final UUID USER_ID = UUID.randomUUID();

    private final Deque<String> answers = new ArrayDeque<>();
    private final List<ClientRequest> requests = new ArrayList<>();
    private GmailReader gmailReader;

    @BeforeEach
    void setUp() {
        GoogleTokenBrokerService broker = mock(GoogleTokenBrokerService.class);
        when(broker.mintToken(new GoogleTokenExchange(USER_ID))).thenReturn(new GoogleTokenResponse("google-token", 3600, ZonedDateTime.now(), USER_ID));

        WebClient webClient = WebClient.builder().baseUrl("https://gmail.example").exchangeFunction(request -> {
            requests.add(request);

            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(answers.remove())
                    .build());
        }).build();

        gmailReader = new GmailReader(webClient, broker);
    }

    @Test
    void searchesAsTheUserAndReadsEachMatch() {
        answers.add("{\"messages\":[{\"id\":\"m1\",\"threadId\":\"t1\"}],\"resultSizeEstimate\":1}");
        answers.add("""
                {"id":"m1","snippet":"Due Friday","internalDate":"1767078000000","payload":{"headers":[
                 {"name":"subject","value":"Invoice"},{"name":"From","value":"Dana <dana@example.com>"}]}}""");

        assertThat(gmailReader.search(USER_ID, "is:unread {from:a from:b}", 5)).containsExactly(
                new GmailReader.Email("m1", "Invoice", "Dana <dana@example.com>", Instant.ofEpochMilli(1767078000000L), "Due Friday"));

        assertThat(requests.getFirst().url().getQuery()).isEqualTo("maxResults=5&q=is:unread {from:a from:b}");
        assertThat(requests).allSatisfy(request ->
                assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer google-token"));
    }

    @Test
    void anEmptyMailboxIsAnEmptyList() {
        answers.add("{\"resultSizeEstimate\":0}");

        assertThat(gmailReader.search(USER_ID, "is:unread", 5)).isEmpty();
    }

    @Test
    void readsThePlainPartOfANestedMessage() {
        answers.add("""
                {"id":"m1","payload":{"mimeType":"multipart/mixed","parts":[{"mimeType":"text/html","body":{"data":"PGI-"}},
                 {"mimeType":"multipart/alternative","parts":[{"mimeType":"text/plain","body":{"data":"SGVsbG8"}}]}]}}""");

        assertThat(gmailReader.read(USER_ID, "m1").text()).isEqualTo("Hello");
    }
}
