package com.solesonic.api.game;

import com.solesonic.model.game.GameBoxScore;
import com.solesonic.model.game.GameDetails;
import com.solesonic.service.game.NbaGameService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GameControllerTest {
    private final NbaGameService nbaGameService = mock();
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new GameController(nbaGameService)).build();

    @Test
    void readsAGameByItsNumber_andNothingElse() throws Exception {
        GameDetails.Team team = new GameDetails.Team("DET", "58", false, List.of("58"), List.of(), List.of(), List.of());
        when(nbaGameService.details("401910236"))
                .thenReturn(new GameDetails("401910236", "in", "Halftime", Instant.parse("2027-01-02T01:30:00Z"), team, team, ""));

        mockMvc.perform(get("/games/nba/401910236"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.home.score").value("58"))
                .andExpect(jsonPath("$.status").value("Halftime"));
        mockMvc.perform(get("/games/nba/401910236&x=1")).andExpect(status().isNotFound());
        verify(nbaGameService, only()).details("401910236");
    }

    @Test
    void readsABoxScore() throws Exception {
        GameBoxScore.Side side = new GameBoxScore.Side("DET", "58", false, List.of("58"), List.of("58"),
                List.of(new GameBoxScore.Player("Cade Cunningham", "G", true, List.of("21"))), List.of());
        when(nbaGameService.boxScore("401910236")).thenReturn(new GameBoxScore("401910236", "in", "Halftime",
                Instant.parse("2027-01-02T01:30:00Z"), List.of(new GameBoxScore.Column("PTS", "Points")), side, side));

        mockMvc.perform(get("/games/nba/401910236/box-score"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.home.players[0].stats[0]").value("21"))
                .andExpect(jsonPath("$.columns[0].label").value("PTS"));
    }
}
