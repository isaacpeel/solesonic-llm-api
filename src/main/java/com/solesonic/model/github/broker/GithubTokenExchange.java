package com.solesonic.model.github.broker;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.Nonnull;

import java.util.UUID;

public record GithubTokenExchange(
        @Nonnull
        @JsonProperty("subject_token")
        UUID subjectToken) {
}
