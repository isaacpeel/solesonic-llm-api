package com.solesonic.service.game;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.solesonic.model.game.GameBoxScore;
import com.solesonic.model.game.GameDetails;
import com.solesonic.service.game.EspnGameSummary.Competition;
import com.solesonic.service.game.EspnGameSummary.Competitor;
import io.micrometer.observation.ObservationRegistry;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * One NBA game's details and box score from ESPN, by the id a card has for it.
 */
@Service
public class NbaGameService {
    private static final Logger log = LoggerFactory.getLogger(NbaGameService.class);

    static final String SUMMARY_URI = "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary?event={gameId}";

    private static final String UPCOMING = "pre";
    private static final String LIVE = "in";
    private static final String OVER = "post";
    private static final Pattern CLOCK_TIME = Pattern.compile("\\d{1,2}:\\d{2}");

    private final RestClient restClient;

    /** Under a client's 30 s refresh, so that everyone with a live game open shares one request. */
    private final Cache<String, GameDetails> games = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(20))
            .maximumSize(200)
            .build();

    private final Cache<String, GameBoxScore> boxScores = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(20))
            .maximumSize(200)
            .build();

    public NbaGameService(RestClient.Builder restClientBuilder) {
        //Not observed: that would send ESPN this request's trace headers.
        this.restClient = restClientBuilder.clone().observationRegistry(ObservationRegistry.NOOP).build();
    }

    public GameDetails details(String gameId) {
        return games.get(gameId, id -> {
            EspnGameSummary summary = read(id);

            return details(id, summary, competition(summary));
        });
    }

    public GameBoxScore boxScore(String gameId) {
        return boxScores.get(gameId, id -> {
            EspnGameSummary summary = read(id);

            return boxScore(id, summary, competition(summary));
        });
    }

    private EspnGameSummary read(String gameId) {
        EspnGameSummary summary;

        try {
            summary = restClient.get().uri(SUMMARY_URI, gameId).retrieve().body(EspnGameSummary.class);
        } catch (HttpClientErrorException.NotFound | HttpClientErrorException.BadRequest _) {
            throw notFound();
        } catch (RestClientException exception) {
            log.warn("Could not read NBA game {} from ESPN ({})", gameId, exception.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The game's details can't be read right now");
        }

        if (summary == null) {
            throw notFound();
        }

        return summary;
    }

    private static Competition competition(EspnGameSummary summary) {
        if (summary.header() == null) {
            throw notFound();
        }

        return stream(summary.header().competitions()).findFirst().orElseThrow(NbaGameService::notFound);
    }

    private static GameBoxScore boxScore(String gameId, EspnGameSummary summary, Competition competition) {
        EspnGameSummary.StatusType type = competition.status() == null ? null : competition.status().type();
        String state = type == null ? "" : text(type.state());
        List<GameBoxScore.Column> columns = tables(summary)
                .findFirst()
                .map(table -> {
                    List<String> names = texts(table.names());
                    List<String> descriptions = texts(table.descriptions());

                    return IntStream.range(0, names.size())
                            .mapToObj(index -> new GameBoxScore.Column(names.get(index), index < descriptions.size() ? descriptions.get(index) : ""))
                            .toList();
                })
                .orElseThrow(NbaGameService::notFound);

        return new GameBoxScore(gameId, state, type == null ? "" : text(type.shortDetail()), Instant.now(), columns,
                side("away", state, summary, competition), side("home", state, summary, competition));
    }

    private static GameBoxScore.Side side(String side, String state, EspnGameSummary summary, Competition competition) {
        Competitor competitor = competitor(side, competition);
        String abbreviation = abbreviation(competitor.team());
        EspnGameSummary.PlayerTable table = ofTeam(summary.boxscore().players(), EspnGameSummary.TeamPlayers::team, abbreviation)
                .flatMap(team -> stream(team.statistics()))
                .findFirst().orElseThrow(NbaGameService::notFound);

        List<GameBoxScore.Player> players = stream(table.athletes())
                .filter(NbaGameService::played)
                .map(row -> new GameBoxScore.Player(name(row), position(row.athlete()), Boolean.TRUE.equals(row.starter()), texts(row.stats())))
                .toList();

        //Before a game there are players, without numbers.
        if (players.isEmpty()) {
            throw notFound();
        }

        return new GameBoxScore.Side(abbreviation, text(competitor.score()), OVER.equals(state) && Boolean.TRUE.equals(competitor.winner()),
                stream(competitor.linescores()).map(period -> text(period.displayValue())).toList(), texts(table.totals()), players,
                stream(table.athletes()).filter(row -> !played(row)).map(NbaGameService::name).filter(name -> !name.isEmpty()).toList());
    }

    private static Stream<EspnGameSummary.PlayerTable> tables(EspnGameSummary summary) {
        return summary.boxscore() == null ? Stream.empty() : stream(summary.boxscore().players()).flatMap(team -> stream(team.statistics()));
    }

    private static boolean played(EspnGameSummary.PlayerRow row) {
        return row.stats() != null && !row.stats().isEmpty();
    }

    private static String name(EspnGameSummary.PlayerRow row) {
        return row.athlete() == null ? "" : text(row.athlete().displayName());
    }

    private static String position(EspnGameSummary.@Nullable Athlete athlete) {
        return athlete == null || athlete.position() == null ? "" : text(athlete.position().abbreviation());
    }

    private static List<String> texts(@Nullable List<String> values) {
        //Kept in place when empty: a position is a column.
        return values == null ? List.of() : values.stream().map(NbaGameService::text).toList();
    }

    private static Competitor competitor(String side, Competition competition) {
        return stream(competition.competitors())
                .filter(candidate -> side.equals(candidate.homeAway()))
                .findFirst().orElseThrow(NbaGameService::notFound);
    }

    private static GameDetails details(String gameId, EspnGameSummary summary, Competition competition) {
        EspnGameSummary.StatusType type = competition.status() == null ? null : competition.status().type();
        String state = type == null ? "" : text(type.state());
        String detail = type == null ? "" : text(type.shortDetail());
        //Before a game it is the start in Eastern time, which the card shows in the user's own; "Postponed" and the like stay.
        String status = UPCOMING.equals(state) && CLOCK_TIME.matcher(detail).find() ? "" : detail;
        String series = stream(summary.seasonseries())
                .filter(candidate -> "season".equals(candidate.type()))
                .map(candidate -> text(candidate.summary()))
                .findFirst().orElse("");

        return new GameDetails(gameId, state, status, Instant.now(), team("away", state, status, summary, competition),
                team("home", state, status, summary, competition), series);
    }

    private static GameDetails.Team team(String side, String state, String status, EspnGameSummary summary, Competition competition) {
        Competitor competitor = competitor(side, competition);
        String abbreviation = abbreviation(competitor.team());
        //A postponed game is over too, for ESPN, with a score of 0-0.
        boolean scored = LIVE.equals(state) || (OVER.equals(state) && status.startsWith("Final"));

        List<GameDetails.Leader> leaders = ofTeam(summary.leaders(), EspnGameSummary.TeamLeaders::team, abbreviation)
                .flatMap(team -> stream(team.leaders()))
                .flatMap(category -> stream(category.leaders()).limit(1)
                        .map(leader -> new GameDetails.Leader(text(category.displayName()), player(leader.athlete()), text(leader.displayValue()))))
                .filter(leader -> !leader.player().isEmpty())
                .toList();

        List<GameDetails.Injury> injuries = OVER.equals(state) ? List.of()
                : ofTeam(summary.injuries(), EspnGameSummary.TeamInjuries::team, abbreviation)
                        .flatMap(team -> stream(team.injuries()))
                        .map(injury -> new GameDetails.Injury(player(injury.athlete()), text(injury.status()),
                                injury.details() == null ? "" : text(injury.details().type())))
                        .filter(injury -> !injury.player().isEmpty())
                        .toList();

        List<GameDetails.Result> lastFive = !UPCOMING.equals(state) ? List.of()
                : ofTeam(summary.lastFiveGames(), EspnGameSummary.TeamResults::team, abbreviation)
                        .flatMap(team -> stream(team.events()))
                        .sorted(Comparator.comparing((EspnGameSummary.Result result) -> text(result.gameDate())).reversed())
                        .map(result -> new GameDetails.Result(text(result.gameResult()), text(result.score()),
                                abbreviation(result.opponent()), "@".equals(result.atVs())))
                        .toList();

        return new GameDetails.Team(abbreviation, scored ? text(competitor.score()) : "",
                scored && Boolean.TRUE.equals(competitor.winner()),
                scored ? stream(competitor.linescores()).map(period -> text(period.displayValue())).toList() : List.of(),
                leaders, injuries, lastFive);
    }

    private static <T> Stream<T> ofTeam(@Nullable List<T> teams, Function<T, EspnGameSummary.@Nullable Team> team, String abbreviation) {
        return stream(teams).filter(candidate -> abbreviation(team.apply(candidate)).equals(abbreviation));
    }

    private static <T> Stream<T> stream(@Nullable List<T> values) {
        return values == null ? Stream.empty() : values.stream().filter(Objects::nonNull);
    }

    private static String abbreviation(EspnGameSummary.@Nullable Team team) {
        return team == null ? "" : text(team.abbreviation());
    }

    private static String player(EspnGameSummary.@Nullable Athlete athlete) {
        return athlete == null ? "" : text(athlete.shortName());
    }

    private static String text(@Nullable String value) {
        return StringUtils.trimToEmpty(value);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No such game");
    }
}
