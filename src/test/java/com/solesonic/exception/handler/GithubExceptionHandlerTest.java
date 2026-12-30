package com.solesonic.exception.handler;

import com.solesonic.exception.github.GithubErrorResponse;
import com.solesonic.exception.github.GithubException;
import com.solesonic.exception.github.GithubException.Failure;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class GithubExceptionHandlerTest {

    @ParameterizedTest
    @CsvSource({"RECONNECT_REQUIRED, 400", "RATE_LIMITED, 429", "UPSTREAM_UNAVAILABLE, 503", "INTERNAL, 500"})
    void answersWithTheFailuresStatusAndCodeAndNeverItsMessage(Failure failure, int status) {
        ResponseEntity<GithubErrorResponse> response =
                new GithubExceptionHandler().handleGithubException(new GithubException(failure, "for the log only"));

        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getBody()).isEqualTo(new GithubErrorResponse(failure.name(), failure.userMessage()));
        assertThat(response.getBody().message()).doesNotContain("for the log only");
    }
}
