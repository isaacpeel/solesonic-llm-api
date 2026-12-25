package com.solesonic.model.speech;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Body of {@code POST /speech}. The voice and model are configuration, so a body naming them is not obeyed. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SpeechRequest(String text) {
}
