package com.solesonic.exception.handler;

import com.solesonic.exception.speech.SpeechException;
import com.solesonic.model.speech.SpeechErrorCode;
import com.solesonic.model.speech.SpeechFailure;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class SpeechExceptionHandlerTest {

    @ParameterizedTest
    @CsvSource({"INVALID_TEXT, 400", "FORBIDDEN, 403", "RATE_LIMITED, 429", "UNAVAILABLE, 503", "TIMEOUT, 504"})
    void eachFailureHasItsOwnStatus(SpeechErrorCode errorCode, int status) {
        ResponseEntity<SpeechFailure> response = new SpeechExceptionHandler().handleSpeech(new SpeechException(errorCode));

        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).isEqualTo(new SpeechFailure(errorCode, errorCode.userMessage()));
    }
}
