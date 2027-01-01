package com.solesonic.model.game;

import java.time.Instant;
import java.util.List;

/**
 * One game as a client shows it when its row on a schedule card is opened. A text or list that isn't known is empty.
 *
 * @param state  {@code pre}, {@code in} or {@code post}
 * @param status such as {@code Halftime} or {@code Final}; empty for a game that is still to start on time
 * @param series how the teams' season series stands
 */
public record GameDetails(String id, String state, String status, Instant asOf, Team away, Team home, String series) {

    /**
     * @param periods  points by quarter, then by overtime
     * @param leaders  of this game once it has started, of the season before that
     * @param injuries as they are now, so none for a finished game
     * @param lastFive newest first, only before the game
     */
    public record Team(String abbreviation, String score, boolean winner, List<String> periods, List<Leader> leaders,
                       List<Injury> injuries, List<Result> lastFive) {
    }

    public record Leader(String category, String player, String value) {
    }

    public record Injury(String player, String status, String reason) {
    }

    public record Result(String result, String score, String opponent, boolean away) {
    }
}
