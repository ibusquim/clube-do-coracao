package br.com.clubedocoracao.matches;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

@Service
public class MatchService {

    private static final Logger log = LoggerFactory.getLogger(MatchService.class);
    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");
    // Free public ESPN API, no key (unofficial: may change without notice). dates=YYYYMM returns the whole month.
    private static final String SCOREBOARD = "https://site.api.espn.com/apis/site/v2/sports/soccer/%s/scoreboard?dates=%s";
    private static final String STANDINGS = "https://site.api.espn.com/apis/v2/sports/soccer/%s/standings";
    // Knockout cup: ESPN has no table for it.
    private static final String NO_TABLE = "Copa do Brasil";
    // ESPN's zone notes (English) -> label shown on the site. An unknown note is shown as ESPN sends it.
    private static final Map<String, String> ZONES = Map.ofEntries(
            Map.entry("champions league", "Champions League"),
            Map.entry("champions league qualifying", "Pré-Champions League"),
            Map.entry("europa league", "Europa League"),
            Map.entry("conference league qualifying", "Pré-Conference League"),
            Map.entry("relegation playoff", "Playoff de rebaixamento"),
            Map.entry("relegation", "Rebaixamento"),
            Map.entry("relegated", "Rebaixamento"),
            Map.entry("qualifies for round of 16", "Oitavas de final"),
            Map.entry("knockout phase playoffs - seeded", "Playoffs (cabeça de chave)"),
            Map.entry("knockout phase playoffs - unseeded", "Playoffs"),
            Map.entry("eliminated", "Eliminado"));
    // Display name -> ESPN league code. Order here is the order of the filter chips.
    static final Map<String, String> LEAGUES = new LinkedHashMap<>();
    static {
        LEAGUES.put("Brasileirão", "bra.1");
        LEAGUES.put("Copa do Brasil", "bra.copa_do_brazil");
        LEAGUES.put("Premier League", "eng.1");
        LEAGUES.put("La Liga", "esp.1");
        LEAGUES.put("Serie A", "ita.1");
        LEAGUES.put("Bundesliga", "ger.1");
        LEAGUES.put("Ligue 1", "fra.1");
        LEAGUES.put("Champions League", "uefa.champions");
    }
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    // With no game live or about to start, ESPN is read only this often.
    private static final Duration IDLE = Duration.ofMinutes(10);
    private static final Duration KICKOFF_SOON = Duration.ofMinutes(15);
    // A "pre" game this far past kickoff was postponed: stop treating it as about to start.
    private static final Duration STALE = Duration.ofHours(3);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    // Per-league cache: a league that fails keeps its last good games.
    private final Map<String, List<Match>> byLeague = new ConcurrentHashMap<>();
    // Last month's games are already finished: read once per month for the results view, not on every refresh.
    private final Map<String, List<Match>> lastMonth = new ConcurrentHashMap<>();
    private volatile YearMonth lastMonthRead;
    private volatile Instant updatedAt;
    private final Map<String, LeagueTable> tables = new ConcurrentHashMap<>();

    public List<Match> matches() {
        return Stream.concat(lastMonth.values().stream(), byLeague.values().stream()).flatMap(List::stream).toList();
    }

    public List<String> leagues() {
        return List.copyOf(LEAGUES.keySet());
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public List<String> tableLeagues() {
        return LEAGUES.keySet().stream().filter(l -> !l.equals(NO_TABLE)).toList();
    }

    public LeagueTable table(String league) {
        return tables.getOrDefault(league, new LeagueTable("", List.of()));
    }

    // Tables only change when games end: every 10 min is enough. A league that fails keeps its last good table.
    @Scheduled(fixedDelayString = "${matches.tables-ms:600000}")
    public void refreshTables() {
        for (String league : tableLeagues()) {
            try {
                tables.put(league, get(STANDINGS.formatted(LEAGUES.get(league)), body -> parseTable(league, body)));
            } catch (Exception e) {
                log.warn("Falha ao atualizar a tabela de {}: {}", league, e.toString());
            }
        }
    }

    // Ticks every 30 s but only calls ESPN when a game is live/near kickoff or IDLE has passed: cost is fixed, not per visitor.
    @Scheduled(fixedDelayString = "${matches.refresh-ms:30000}")
    public void refresh() {
        Instant now = Instant.now();
        if (updatedAt != null && !busy(matches(), now) && updatedAt.isAfter(now.minus(IDLE))) return;
        var month = YearMonth.now(BRASILIA);
        if (!month.minusMonths(1).equals(lastMonthRead)) {
            boolean ok = true;
            for (var league : LEAGUES.entrySet()) {
                try {
                    lastMonth.put(league.getKey(), fetch(league.getKey(), league.getValue(), month.minusMonths(1)));
                } catch (Exception e) {
                    ok = false; // try again on the next refresh
                    log.warn("Falha ao ler o mês passado de {}: {}", league.getKey(), e.toString());
                }
            }
            if (ok) lastMonthRead = month.minusMonths(1);
        }
        LEAGUES.forEach((name, code) -> {
            try {
                List<Match> all = new ArrayList<>(fetch(name, code, month));
                all.addAll(fetch(name, code, month.plusMonths(1)));
                byLeague.put(name, List.copyOf(all));
            } catch (Exception e) {
                log.warn("Falha ao atualizar jogos de {}: {}", name, e.toString());
            }
        });
        updatedAt = now;
    }

    static boolean busy(List<Match> list, Instant now) {
        return list.stream().anyMatch(m -> m.state().equals("in")
                || (m.state().equals("pre") && m.date() != null
                && m.date().isBefore(now.plus(KICKOFF_SOON)) && m.date().isAfter(now.minus(STALE))));
    }

    private List<Match> fetch(String league, String code, YearMonth month) throws Exception {
        return get(SCOREBOARD.formatted(code, month.format(MONTH)), body -> parse(league, body));
    }

    private <T> T get(String url, Function<InputStream, T> parser) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "ClubeDoCoracao/1.0").build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
        boolean gzip = res.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent();
        try (InputStream body = gzip ? new GZIPInputStream(res.body()) : res.body()) { // ESPN sends gzip unasked
            return parser.apply(body);
        }
    }

    static LeagueTable parseTable(String league, InputStream json) {
        JsonNode root = JSON.readTree(json);
        String season = season(root);
        List<Standing> out = new ArrayList<>();
        for (JsonNode e : root.path("children").path(0).path("standings").path("entries")) {
            Map<String, Integer> stat = new HashMap<>();
            for (JsonNode s : e.path("stats")) stat.put(s.path("name").asString(""), s.path("value").asInt(0));
            JsonNode team = e.path("team");
            out.add(new Standing(stat.getOrDefault("rank", 0), team.path("shortDisplayName").asString(""),
                    https(team.path("logos").path(0).path("href").asString("")), stat.getOrDefault("points", 0),
                    stat.getOrDefault("gamesPlayed", 0), stat.getOrDefault("wins", 0), stat.getOrDefault("ties", 0),
                    stat.getOrDefault("losses", 0), stat.getOrDefault("pointsFor", 0), stat.getOrDefault("pointsAgainst", 0),
                    zone(league, season, stat.getOrDefault("rank", 0), team.path("shortDisplayName").asString(""),
                            e.path("note").path("description").asString(""))));
        }
        out.sort(Comparator.comparingInt(Standing::rank));
        return new LeagueTable(season, out);
    }

    // "2026" or "2026-27" -> "2026" or "2026/27".
    private static String season(JsonNode root) {
        int year = root.path("season").path("year").asInt(0);
        for (JsonNode s : root.path("seasons"))
            if (s.path("year").asInt(-1) == year) return s.path("seasonYears").asString("").replace('-', '/');
        return year > 0 ? String.valueOf(year) : "";
    }

    static String zone(String league, String season, int rank, String team, String note) {
        // ESPN sends no zones for the Brasileirão. The spots move every year with the cup winners, so each
        // finished season is written here as it ended; any other season gets the base rule (G4, G6, 7th-12th, Z4).
        // shortcut: add the next season's final spots here when it ends.
        if (league.equals("Brasileirão")) {
            boolean y2026 = season.equals("2026");
            // 2026: Palmeiras won the Libertadores and Grêmio (16th) the Copa do Brasil, so the spots moved down:
            // 1st-5th group stage, 6th-7th qualifiers, 8th-13th Sul-Americana (CBF final table, 03/12/2026).
            if (y2026 && team.equals("Grêmio")) return "Libertadores (Copa do Brasil)";
            if (rank >= 1 && rank <= (y2026 ? 5 : 4)) return "Libertadores";
            if (rank >= 1 && rank <= (y2026 ? 7 : 6)) return "Pré-Libertadores";
            if (rank >= 1 && rank <= (y2026 ? 13 : 12)) return "Sul-Americana";
            if (rank >= 17) return "Rebaixamento";
            return null;
        }
        return note.isBlank() ? null : ZONES.getOrDefault(note.strip().toLowerCase(), note.strip());
    }

    static List<Match> parse(String league, InputStream json) {
        List<Match> out = new ArrayList<>();
        for (JsonNode e : JSON.readTree(json).path("events")) {
            JsonNode game = e.path("competitions").path(0);
            Match.Side home = null, away = null;
            for (JsonNode c : game.path("competitors")) {
                var side = new Match.Side(c.path("team").path("shortDisplayName").asString(""),
                        https(c.path("team").path("logo").asString("")), c.path("score").asString(""));
                if (c.path("homeAway").asString("").equals("home")) home = side; else away = side;
            }
            if (home == null || away == null) continue;
            JsonNode status = e.path("status");
            out.add(new Match(e.path("id").asString(""), league, date(e.path("date").asString("")),
                    status.path("type").path("state").asString(""), status.path("displayClock").asString(""),
                    status.path("type").path("shortDetail").asString(""), home, away,
                    game.path("venue").path("fullName").asString(""),
                    game.path("venue").path("address").path("city").asString("")));
        }
        return out;
    }

    // Logo URLs end up in <img src>: accept only https.
    private static String https(String url) {
        return url.startsWith("https://") ? url : null;
    }

    private static Instant date(String s) {
        try {
            return OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant(); // ESPN omits seconds: "2026-12-03T00:30Z"
        } catch (Exception e) {
            return null;
        }
    }
}
