package com.solesonic.service.game;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The parts of ESPN's (undocumented) game summary that are read. Any of them can be missing.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record EspnGameSummary(@Nullable Header header, @Nullable List<TeamLeaders> leaders, @Nullable List<TeamInjuries> injuries,
                       @Nullable List<TeamResults> lastFiveGames, @Nullable List<Series> seasonseries,
                       @Nullable BoxScore boxscore) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Header(@Nullable List<Competition> competitions) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Competition(@Nullable List<Competitor> competitors, @Nullable Status status) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Status(@Nullable StatusType type) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record StatusType(@Nullable String state, @Nullable String shortDetail) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Competitor(@Nullable String homeAway, @Nullable Team team, @Nullable String score, @Nullable Boolean winner,
                      @Nullable List<DisplayValue> linescores) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Team(@Nullable String abbreviation) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record DisplayValue(@Nullable String displayValue) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TeamLeaders(@Nullable Team team, @Nullable List<Category> leaders) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Category(@Nullable String displayName, @Nullable List<Leader> leaders) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Leader(@Nullable String displayValue, @Nullable Athlete athlete) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Athlete(@Nullable String shortName, @Nullable String displayName, @Nullable Position position) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Position(@Nullable String abbreviation) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record BoxScore(@Nullable List<TeamPlayers> players) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TeamPlayers(@Nullable Team team, @Nullable List<PlayerTable> statistics) {
    }

    /** {@code names} label the columns of {@code totals} and of each player's {@code stats}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record PlayerTable(@Nullable List<String> names, @Nullable List<String> descriptions, @Nullable List<String> totals,
                       @Nullable List<PlayerRow> athletes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PlayerRow(@Nullable Athlete athlete, @Nullable Boolean starter, @Nullable List<String> stats) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TeamInjuries(@Nullable Team team, @Nullable List<Injury> injuries) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Injury(@Nullable String status, @Nullable Athlete athlete, @Nullable InjuryDetails details) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record InjuryDetails(@Nullable String type) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TeamResults(@Nullable Team team, @Nullable List<Result> events) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Result(@Nullable String atVs, @Nullable String gameDate, @Nullable String score, @Nullable String gameResult,
                  @Nullable Team opponent) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Series(@Nullable String type, @Nullable String summary) {
    }
}
