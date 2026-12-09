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
    private static final String PAST_STANDINGS = STANDINGS + "?season=%d";
    // Seasons offered on the tables page: the current one and the 9 before it. ESPN has older ones too.
    static final int SEASONS = 10;
    private static final LeagueTable NO_TABLE_YET = new LeagueTable(0, "", List.of(), List.of());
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
    // Past seasons never change: each one is read from ESPN the first time someone opens it, then kept.
    // At most 7 leagues x 9 seasons (small tables), and only seasons listed by ESPN can be asked for.
    private final Map<String, LeagueTable> pastTables = new ConcurrentHashMap<>();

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

    /** year null: the current season. A year outside the offered seasons gives an empty table. */
    public LeagueTable table(String league, Integer year) {
        LeagueTable now = tables.getOrDefault(league, NO_TABLE_YET);
        if (year == null || year == now.year()) return now;
        if (now.seasons().stream().noneMatch(s -> s.year() == year)) return NO_TABLE_YET;
        LeagueTable past = pastTables.computeIfAbsent(league + "/" + year, k -> {
            try {
                return get(PAST_STANDINGS.formatted(LEAGUES.get(league), year), body -> parseTable(league, body));
            } catch (Exception e) {
                log.warn("Falha ao ler a tabela {} de {}: {}", year, league, e.toString());
                return null; // not cached: the next visit tries again
            }
        });
        return past == null ? NO_TABLE_YET : past;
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
        int year = root.path("season").path("year").asInt(0);
        List<LeagueTable.Season> seasons = new ArrayList<>();
        for (JsonNode s : root.path("seasons")) // the season shown and the ones before it
            if (s.path("year").asInt(0) <= year)
                seasons.add(new LeagueTable.Season(s.path("year").asInt(0), s.path("seasonYears").asString("").replace('-', '/')));
        seasons.sort(Comparator.comparingInt(LeagueTable.Season::year).reversed());
        if (seasons.size() > SEASONS) seasons.subList(SEASONS, seasons.size()).clear();
        String label = seasons.stream().filter(s -> s.year() == year).map(LeagueTable.Season::label).findFirst()
                .orElse(year > 0 ? String.valueOf(year) : "");
        JsonNode children = root.path("children");
        List<LeagueTable.Group> groups = new ArrayList<>();
        for (JsonNode child : children) {
            List<Standing> rows = new ArrayList<>();
            for (JsonNode e : child.path("standings").path("entries")) {
                Map<String, Integer> stat = new HashMap<>();
                for (JsonNode s : e.path("stats")) stat.put(s.path("name").asString(""), s.path("value").asInt(0));
                JsonNode team = e.path("team");
                String name = team.path("shortDisplayName").asString("");
                int rank = stat.getOrDefault("rank", 0);
                rows.add(new Standing(rank, name, https(team.path("logos").path(0).path("href").asString("")),
                        stat.getOrDefault("points", 0), stat.getOrDefault("gamesPlayed", 0), stat.getOrDefault("wins", 0),
                        stat.getOrDefault("ties", 0), stat.getOrDefault("losses", 0), stat.getOrDefault("pointsFor", 0),
                        stat.getOrDefault("pointsAgainst", 0),
                        zone(league, year, rank, name, e.path("note").path("description").asString(""))));
            }
            rows.sort(Comparator.comparingInt(Standing::rank));
            // Old Champions League seasons have 8 groups ("UEFA Champions League - Group A" -> "Grupo A");
            // a league has one table and no group name.
            String group = children.size() > 1 ? child.path("name").asString("").replaceFirst("(?i)^.*\\bgroup\\s+", "Grupo ") : null;
            groups.add(new LeagueTable.Group(group, rows));
        }
        return new LeagueTable(year, label, groups, seasons);
    }

    // Brasileirão continental spots as each season ended, by team (ESPN sends none). The spots move every year
    // with the cup winners, so they are written per season; "(…)" marks a team that got in by a title instead
    // of its league position. Sources: final tables and CBF/press lists of each December (see the PR).
    // shortcut: when a season ends, add its line here; until then it gets the base rule (G4, G6, 7th-12th).
    private static final Map<Integer, Map<String, String>> BRASILEIRAO = Map.of(
            2017, spots("Corinthians, Palmeiras, Santos, Grêmio, Cruzeiro, Flamengo", "Vasco, Chapecoense",
                    "Atlético-MG, Botafogo, Athletico-PR, Bahia, São Paulo, Fluminense"),
            2018, spots("Palmeiras, Flamengo, Internacional, Grêmio, Athletico-PR (campeão da Sul-Americana), Cruzeiro (campeão da Copa do Brasil)",
                    "São Paulo, Atlético-MG", "Botafogo, Santos, Bahia, Fluminense, Corinthians, Chapecoense"),
            2019, spots("Flamengo, Santos, Palmeiras, Grêmio, Athletico-PR, São Paulo", "Internacional, Corinthians",
                    "Fortaleza, Goiás, Bahia, Vasco, Atlético-MG, Fluminense"),
            2020, spots("Flamengo, Internacional, Atlético-MG, São Paulo, Fluminense, Palmeiras (campeão da Libertadores)",
                    "Grêmio, Santos", "Athletico-PR, Bragantino, Ceará, Corinthians, Atlético-GO, Bahia"),
            2021, spots("Atlético-MG, Flamengo, Palmeiras, Fortaleza, Corinthians, Bragantino, Athletico-PR (campeão da Sul-Americana)",
                    "Fluminense, América-MG", "Atlético-GO, Santos, Ceará, Internacional, São Paulo, Cuiabá"),
            2022, spots("Palmeiras, Internacional, Fluminense, Corinthians, Flamengo, Athletico-PR",
                    "Atlético-MG, Fortaleza", "São Paulo, América-MG, Botafogo, Santos, Goiás, Bragantino"),
            2023, spots("Palmeiras, Grêmio, Atlético-MG, Flamengo, Fluminense (campeão da Libertadores), São Paulo (campeão da Copa do Brasil)",
                    "Botafogo, Bragantino", "Athletico-PR, Internacional, Fortaleza, Cuiabá, Corinthians, Cruzeiro"),
            2024, spots("Botafogo, Palmeiras, Flamengo, Fortaleza, Internacional, São Paulo", "Corinthians, Bahia",
                    "Cruzeiro, Vasco, Vitória, Atlético-MG, Fluminense, Grêmio"),
            2025, spots("Flamengo, Palmeiras, Cruzeiro, Mirassol, Fluminense, Corinthians (campeão da Copa do Brasil)",
                    "Botafogo, Bahia", "São Paulo, Grêmio, Bragantino, Atlético-MG, Santos, Vasco"),
            2026, spots("Flamengo, Palmeiras, Cruzeiro, Fluminense, Bahia, Grêmio (campeão da Copa do Brasil)", "Athletico-PR, Santos",
                    "Bragantino, Vasco, Atlético-MG, São Paulo, Corinthians, Coritiba"));
    private static final int LAST_KNOWN = 2026;

    // "Cruzeiro (campeão da Copa do Brasil)" -> Cruzeiro: "Libertadores (campeão da Copa do Brasil)".
    private static Map<String, String> spots(String libertadores, String pre, String sulAmericana) {
        Map<String, String> out = new HashMap<>();
        for (var zone : Map.of("Libertadores", libertadores, "Pré-Libertadores", pre, "Sul-Americana", sulAmericana).entrySet())
            for (String item : zone.getValue().split(",\\s*")) {
                int why = item.indexOf(" (");
                out.put(why < 0 ? item : item.substring(0, why), why < 0 ? zone.getKey() : zone.getKey() + item.substring(why));
            }
        return Map.copyOf(out);
    }

    static String zone(String league, int year, int rank, String team, String note) {
        if (league.equals("Brasileirão")) {
            if (rank >= 17) return "Rebaixamento"; // 17th-20th in every season since 2006
            Map<String, String> spots = BRASILEIRAO.get(year);
            if (spots != null) return spots.get(team);
            if (year <= LAST_KNOWN) return null; // older than the seasons offered
            if (rank >= 1 && rank <= 4) return "Libertadores";
            if (rank >= 1 && rank <= 6) return "Pré-Libertadores";
            if (rank >= 1 && rank <= 12) return "Sul-Americana";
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
