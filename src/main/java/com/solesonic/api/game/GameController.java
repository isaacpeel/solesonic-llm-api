package com.solesonic.api.game;

import com.solesonic.model.game.GameBoxScore;
import com.solesonic.model.game.GameDetails;
import com.solesonic.service.game.NbaGameService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The details of a game on a schedule card, read when the user opens it, and the box score that keeps a live box score card up to date.
 */
@RestController
@RequestMapping("/games")
public class GameController {

    private final NbaGameService nbaGameService;

    public GameController(NbaGameService nbaGameService) {
        this.nbaGameService = nbaGameService;
    }

    @GetMapping("/nba/{gameId:\\d{1,12}}")
    public ResponseEntity<GameDetails> nba(@PathVariable String gameId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(nbaGameService.details(gameId));
    }

    @GetMapping("/nba/{gameId:\\d{1,12}}/box-score")
    public ResponseEntity<GameBoxScore> nbaBoxScore(@PathVariable String gameId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(nbaGameService.boxScore(gameId));
    }
}
