package com.solesonic.model.game;

import java.time.Instant;
import java.util.List;

/**
 * A game's box score as it is now: what changes on a box score card while its game is on. A text or list that isn't known is empty.
 *
 * @param state {@code in} or {@code post}
 */
public record GameBoxScore(String id, String state, String status, Instant asOf, List<Column> columns, Side away, Side home) {

    public record Column(String label, String name) {
    }

    /**
     * @param periods points by quarter, then by overtime
     * @param totals  the team's, in the columns' order
     */
    public record Side(String abbreviation, String score, boolean winner, List<String> periods, List<String> totals,
                       List<Player> players, List<String> didNotPlay) {
    }

    /** @param stats in the columns' order */
    public record Player(String name, String position, boolean starter, List<String> stats) {
    }
}
