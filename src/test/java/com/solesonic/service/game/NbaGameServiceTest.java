package com.solesonic.service.game;

import com.solesonic.model.game.GameBoxScore;
import com.solesonic.model.game.GameDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NbaGameServiceTest {
    private static final String GAME = "401910236";
    private static final String URL = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary?event=" + GAME;

    private static final String SUMMARY = """
            {"header": {"id": "401910236", "competitions": [{"competitors": [
                {"homeAway": "home", "team": {"abbreviation": "DET"}, "score": "%2$s", "winner": true, "linescores": [{"displayValue": "30"}, {"displayValue": "28"}]},
                {"homeAway": "away", "team": {"abbreviation": "ORL"}, "score": "%2$s", "linescores": [{"displayValue": "25"}, {"displayValue": "31"}]}],
              "status": {"type": %1$s}}]},
             "leaders": [{"team": {"abbreviation": "DET"}, "leaders": [{"name": "points", "displayName": "Points",
                "leaders": [{"displayValue": "15.1", "athlete": {"shortName": "D. Robinson"}}, {"displayValue": "9", "athlete": {"shortName": "B. Second"}}]}]}],
             "injuries": [{"team": {"abbreviation": "ORL"}, "injuries": [{"status": "Out", "athlete": {"shortName": "J. Collins"}, "details": {"type": "Ankle"}},
                {"status": "Out", "athlete": {"shortName": "N. Details"}}]}],
             "lastFiveGames": [{"team": {"abbreviation": "DET"}, "events": [
                {"atVs": "@", "gameDate": "2026-12-23T01:00Z", "score": "127-117", "gameResult": "W", "opponent": {"abbreviation": "OKC"}},
                {"atVs": "vs", "gameDate": "2026-12-26T01:00Z", "score": "129-102", "gameResult": "L", "opponent": {"abbreviation": "ATL"}}]}],
             "seasonseries": [{"type": "season", "summary": "Series tied 1-1"}]}
            """;

    private static final String BOX_SCORE = """
            {"header": {"competitions": [{"competitors": [
                {"homeAway": "home", "team": {"abbreviation": "DET"}, "score": "58", "winner": true, "linescores": [{"displayValue": "58"}]},
                {"homeAway": "away", "team": {"abbreviation": "ORL"}, "score": "56"}],
              "status": {"type": {"state": "%s", "shortDetail": "Halftime"}}}]},
             "boxscore": {"players": [
                {"team": {"abbreviation": "ORL"}, "statistics": [{"names": ["MIN", "PTS"], "descriptions": ["Minutes", "Points"], "totals": ["", "56"],
                  "athletes": [{"starter": true, "athlete": {"displayName": "Paolo Banchero", "position": {"abbreviation": "F"}}, "stats": %s}]}]},
                {"team": {"abbreviation": "DET"}, "statistics": [{"names": ["MIN", "PTS"], "descriptions": ["Minutes", "Points"], "totals": ["", "58"],
                  "athletes": [{"starter": false, "athlete": {"displayName": "Ausar Thompson"}, "stats": ["12", "9"]},
                               {"starter": false, "athlete": {"displayName": "Did Not"}, "stats": []}]}]}]}}
            """;

    private MockRestServiceServer espn;
    private NbaGameService nbaGameService;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        espn = MockRestServiceServer.bindTo(builder).build();
        nbaGameService = new NbaGameService(builder);
    }

    private GameDetails details(String status, String score) {
        espn.expect(once(), requestTo(URL)).andRespond(withSuccess(SUMMARY.formatted(status, score), MediaType.APPLICATION_JSON));

        return nbaGameService.details(GAME);
    }

    @Test
    void anUpcomingGame_hasFormLeadersAndInjuries_andNoScore() {
        GameDetails game = details("{\"state\": \"pre\", \"shortDetail\": \"1/1 - 7:30 PM EST\"}", "0");

        assertThat(game.status()).isEmpty();
        assertThat(game.series()).isEqualTo("Series tied 1-1");
        assertThat(game.home()).isEqualTo(new GameDetails.Team("DET", "", false, List.of(),
                List.of(new GameDetails.Leader("Points", "D. Robinson", "15.1")), List.of(),
                List.of(new GameDetails.Result("L", "129-102", "ATL", false), new GameDetails.Result("W", "127-117", "OKC", true))));
        assertThat(game.away().injuries()).containsExactly(new GameDetails.Injury("J. Collins", "Out", "Ankle"),
                new GameDetails.Injury("N. Details", "Out", ""));
    }

    @Test
    void aLiveGame_hasItsScoreByPeriod_andIsReadOnceForEveryone() {
        GameDetails game = details("{\"state\": \"in\", \"shortDetail\": \"5:11 - 3rd\"}", "58");

        assertThat(game.status()).isEqualTo("5:11 - 3rd");
        assertThat(game.home().score()).isEqualTo("58");
        assertThat(game.away().periods()).containsExactly("25", "31");
        assertThat(game.home().lastFive()).isEmpty();
        assertThat(nbaGameService.details(GAME)).isSameAs(game);
        espn.verify();
    }

    @Test
    void aFinishedGame_hasAWinner_andNotTodaysInjuries() {
        GameDetails game = details("{\"state\": \"post\", \"shortDetail\": \"Final\"}", "95");

        assertThat(game.home().winner()).isTrue();
        assertThat(game.away().injuries()).isEmpty();
    }

    @Test
    void aPostponedGame_hasNoScore() {
        GameDetails game = details("{\"state\": \"post\", \"shortDetail\": \"Postponed\"}", "0");

        assertThat(game.status()).isEqualTo("Postponed");
        assertThat(game.home()).extracting(GameDetails.Team::score, GameDetails.Team::winner).containsExactly("", false);
    }

    @Test
    void aBoxScore_hasEachTeamsPlayers_andIsReadOnceForEveryone() {
        espn.expect(once(), requestTo(URL)).andRespond(withSuccess(BOX_SCORE.formatted("in", "[\"15\", \"20\"]"), MediaType.APPLICATION_JSON));

        GameBoxScore boxScore = nbaGameService.boxScore(GAME);

        assertThat(boxScore.status()).isEqualTo("Halftime");
        assertThat(boxScore.columns()).containsExactly(new GameBoxScore.Column("MIN", "Minutes"), new GameBoxScore.Column("PTS", "Points"));
        assertThat(boxScore.away().players()).containsExactly(new GameBoxScore.Player("Paolo Banchero", "F", true, List.of("15", "20")));
        assertThat(boxScore.home()).isEqualTo(new GameBoxScore.Side("DET", "58", false, List.of("58"), List.of("", "58"),
                List.of(new GameBoxScore.Player("Ausar Thompson", "", false, List.of("12", "9"))), List.of("Did Not")));
        assertThat(nbaGameService.boxScore(GAME)).isSameAs(boxScore);
        espn.verify();
    }

    @Test
    void aGameWithoutNumbersYet_hasNoBoxScore() {
        espn.expect(requestTo(URL)).andRespond(withSuccess(BOX_SCORE.formatted("pre", "[]"), MediaType.APPLICATION_JSON));
        espn.expect(requestTo(URL)).andRespond(withSuccess(SUMMARY.formatted("{\"state\": \"pre\"}", "0"), MediaType.APPLICATION_JSON));

        for (int read = 0; read < 2; read++) {
            assertThatThrownBy(() -> nbaGameService.boxScore(GAME)).isInstanceOfSatisfying(ResponseStatusException.class,
                    exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Test
    void aGameEspnDoesNotHave_isNotFound_andAFailureIsNotKept() {
        espn.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        espn.expect(requestTo(URL)).andRespond(withServerError());
        espn.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        for (HttpStatus status : List.of(HttpStatus.NOT_FOUND, HttpStatus.BAD_GATEWAY, HttpStatus.NOT_FOUND)) {
            assertThatThrownBy(() -> nbaGameService.details(GAME)).isInstanceOfSatisfying(ResponseStatusException.class,
                    exception -> assertThat(exception.getStatusCode()).isEqualTo(status));
        }
    }
}
