package br.com.clubedocoracao.matches;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.Year;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Everything beyond the scoreboard: match page, team page, top scorers and knockout brackets.
 * Cost (see CLAUDE.md): match and team pages are read from ESPN only when someone opens them and kept for a while;
 * scorers and brackets are read on a fixed schedule, never per visitor.
 */
@Service
public class DetailService {

    private static final Logger log = LoggerFactory.getLogger(DetailService.class);
    // lang=pt: ESPN writes the play-by-play and phase notes in Portuguese.
    private static final String SUMMARY = Espn.SITE + "%s/summary?event=%s&lang=pt&region=br";
    private static final String RESULTS = Espn.SITE + "%s/teams/%s/schedule?lang=pt&region=br";
    private static final String FIXTURES = RESULTS + "&fixture=true";
    private static final String LEADERS = Espn.SITE + "%s/statistics";
    private static final String YEAR = Espn.SITE + "%s/scoreboard?dates=%d&limit=500&lang=pt&region=br";
    /** Competitions with a knockout bracket. */
    static final List<String> CUPS = List.of("Copa do Brasil", "Libertadores", "Sul-Americana", "Champions League");
    // ESPN phase slug -> name shown; the bracket starts at the round of 16 (earlier rounds are dozens of ties).
    private static final Map<String, String> PHASES = new LinkedHashMap<>();
    static {
        PHASES.put("round-of-16", "Oitavas de final");
        PHASES.put("quarterfinals", "Quartas de final");
        PHASES.put("semifinals", "Semifinal");
        PHASES.put("final", "Final");
    }
    // ESPN stat name -> label, in the order shown on the match page.
    private static final Map<String, String> STATS = new LinkedHashMap<>();
    static {
        STATS.put("possessionPct", "Posse de bola");
        STATS.put("totalShots", "Finalizações");
        STATS.put("shotsOnTarget", "Finalizações no gol");
        STATS.put("wonCorners", "Escanteios");
        STATS.put("foulsCommitted", "Faltas");
        STATS.put("offsides", "Impedimentos");
        STATS.put("yellowCards", "Cartões amarelos");
        STATS.put("redCards", "Cartões vermelhos");
        STATS.put("saves", "Defesas");
        STATS.put("totalPasses", "Passes");
        STATS.put("accuratePasses", "Passes certos");
    }
    private static final int TOP = 10;
    // Caps the per-page caches (memory): past that, the cache is emptied and fills again from the next visits.
    private static final int MAX_CACHED = 300;
    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");

    private final MatchService matches;
    private final Map<String, Cached<MatchDetail>> details = new ConcurrentHashMap<>();
    private final Map<String, Cached<TeamPage>> teams = new ConcurrentHashMap<>();
    private final Map<String, Leaders> leaders = new ConcurrentHashMap<>();
    private final Map<String, Bracket> brackets = new ConcurrentHashMap<>();

    public DetailService(MatchService matches) {
        this.matches = matches;
    }

    /** side: "home" or "away". player/other: scorer and assist, carded player, or player in and player out. */
    public record Event(String type, String minute, String side, String player, String other) {
    }

    public record Player(String number, String name, String position) {
    }

    public record Lineup(String formation, List<Player> starters, List<Player> bench) {
    }

    public record Stat(String label, String home, String away) {
    }

    public record Meeting(Instant date, String home, String homeScore, String away, String awayScore) {
    }

    public record Play(String minute, String text) {
    }

    public record MatchDetail(Match match, Integer attendance, List<Event> events, Lineup home, Lineup away,
                              List<Stat> stats, List<Meeting> headToHead, List<Play> plays) {
    }

    public record TeamPage(String id, String name, String logo, String league, Standing standing,
                           List<Match> upcoming, List<Match> results) {
    }

    public record Scorer(String name, String team, String teamId, String logo, int value, int matches) {
    }

    public record Leaders(List<Scorer> goals, List<Scorer> assists) {
    }

    public record Leg(String id, Instant date, String home, String homeScore, String away, String awayScore,
                      String state, String detail) {
    }

    /** One knockout tie: one or two legs. agg*: goals over both legs; pens*: shootout; winnerId once decided. */
    public record Tie(Match.Side a, Match.Side b, List<Leg> legs, Integer aggA, Integer aggB,
                      Integer pensA, Integer pensB, String winnerId) {
    }

    public record Round(String name, List<Tie> ties) {
    }

    public record Bracket(String season, List<Round> rounds) {
    }

    private record Cached<T>(T value, Instant until) {
    }

    // ---------- Match page ----------

    /** null when the league or id is unknown or ESPN fails. */
    public MatchDetail match(String league, String id) {
        String code = MatchService.LEAGUES.get(league);
        if (code == null || id == null || !id.matches("\\d{1,12}")) return null; // ids go into the ESPN URL
        return cached(details, league + "/" + id, () -> {
            MatchDetail d = Espn.get(SUMMARY.formatted(code, id), body -> parseSummary(league, id, body));
            // Live: 30 s, like the scoreboard. Scheduled: 10 min (lineups appear near kickoff). Finished: a day.
            Duration ttl = switch (d.match().state()) {
                case "in" -> Duration.ofSeconds(30);
                case "post" -> Duration.ofHours(24);
                default -> Duration.ofMinutes(10);
            };
            return new Cached<>(d, Instant.now().plus(ttl));
        });
    }

    static MatchDetail parseSummary(String league, String id, InputStream json) {
        JsonNode root = Espn.JSON.readTree(json);
        JsonNode game = root.path("header").path("competitions").path(0);
        Match.Side home = null, away = null;
        for (JsonNode c : game.path("competitors")) {
            JsonNode team = c.path("team");
            var side = new Match.Side(team.path("id").asString(""), team.path("shortDisplayName").asString(team.path("displayName").asString("")).strip(),
                    Espn.https(team.path("logos").path(0).path("href").asString(team.path("logo").asString(""))), c.path("score").asString(""));
            if (c.path("homeAway").asString("").equals("home")) home = side; else away = side;
        }
        if (home == null || away == null) throw new IllegalStateException("jogo sem os dois times: " + id);
        JsonNode status = game.path("status");
        JsonNode venue = root.path("gameInfo").path("venue");
        Match match = new Match(id, league, Espn.date(game.path("date").asString("")), status.path("type").path("state").asString(""),
                status.path("displayClock").asString(""), status.path("type").path("shortDetail").asString(""), home, away,
                venue.path("fullName").asString(""), venue.path("address").path("city").asString(""));

        String homeId = home.id();
        List<Event> events = new ArrayList<>();
        for (JsonNode k : root.path("keyEvents")) {
            String type = eventType(k.path("type").path("type").asString(""));
            if (type == null) continue;
            JsonNode who = k.path("participants");
            String side = k.path("team").path("id").asString("").equals(homeId) ? "home" : "away";
            events.add(new Event(type, k.path("clock").path("displayValue").asString(""), side,
                    who.path(0).path("athlete").path("displayName").asString(""),
                    who.path(1).path("athlete").path("displayName").asString("")));
        }

        Lineup homeLineup = null, awayLineup = null;
        for (JsonNode r : root.path("rosters")) {
            List<Player> starters = new ArrayList<>(), bench = new ArrayList<>();
            for (JsonNode p : r.path("roster")) {
                var player = new Player(p.path("jersey").asString(""), p.path("athlete").path("displayName").asString(""),
                        p.path("position").path("abbreviation").asString(""));
                (p.path("starter").asBoolean(false) ? starters : bench).add(player);
            }
            var lineup = new Lineup(r.path("formation").asString(""), starters, bench);
            if (r.path("homeAway").asString("").equals("home")) homeLineup = lineup; else awayLineup = lineup;
        }

        Map<String, String> homeStats = new LinkedHashMap<>(), awayStats = new LinkedHashMap<>();
        for (JsonNode t : root.path("boxscore").path("teams")) {
            var into = t.path("team").path("id").asString("").equals(homeId) ? homeStats : awayStats;
            for (JsonNode s : t.path("statistics")) into.put(s.path("name").asString(""), s.path("displayValue").asString(""));
        }
        List<Stat> stats = new ArrayList<>();
        STATS.forEach((key, label) -> {
            if (!homeStats.containsKey(key) || !awayStats.containsKey(key)) return;
            String suffix = key.equals("possessionPct") ? "%" : "";
            stats.add(new Stat(label, homeStats.get(key) + suffix, awayStats.get(key) + suffix));
        });

        List<Meeting> h2h = new ArrayList<>();
        for (JsonNode series : root.path("seasonseries")) {
            if (!series.path("type").asString("").equals("head-to-head")) continue;
            for (JsonNode e : series.path("events")) {
                if (e.path("id").asString("").equals(id) || h2h.size() == 5) continue;
                String h = "", hs = "", a = "", as = "";
                for (JsonNode c : e.path("competitors")) {
                    String name = c.path("team").path("displayName").asString(""), score = c.path("score").asString("");
                    if (c.path("homeAway").asString("").equals("home")) { h = name; hs = score; } else { a = name; as = score; }
                }
                h2h.add(new Meeting(Espn.date(e.path("date").asString("")), h, hs, a, as));
            }
        }

        // Newest first, like a live feed; capped so a 100-play game stays a small response.
        List<Play> plays = new ArrayList<>();
        for (JsonNode c : root.path("commentary")) {
            String text = c.path("text").asString("");
            if (!text.isBlank()) plays.add(new Play(c.path("time").path("displayValue").asString(""), text));
        }
        Collections.reverse(plays);
        if (plays.size() > 120) plays = plays.subList(0, 120);

        Integer attendance = root.path("gameInfo").has("attendance") ? root.path("gameInfo").path("attendance").asInt(0) : null;
        return new MatchDetail(match, attendance == null || attendance == 0 ? null : attendance, events,
                homeLineup, awayLineup, stats, h2h, List.copyOf(plays));
    }

    // ESPN key event type -> ours; kickoff, half time, delays and the like are left out.
    static String eventType(String espn) {
        if (espn.contains("own-goal")) return "own-goal";
        if (espn.startsWith("penalty---saved") || espn.startsWith("penalty---missed")) return "missed-penalty";
        if (espn.startsWith("penalty")) return "penalty";
        if (espn.startsWith("goal")) return "goal";
        if (espn.contains("red-card")) return "red";
        if (espn.contains("yellow-card")) return "yellow";
        if (espn.equals("substitution")) return "sub";
        return null;
    }

    // ---------- Team page ----------

    public TeamPage team(String league, String id) {
        String code = MatchService.LEAGUES.get(league);
        if (code == null || id == null || !id.matches("\\d{1,10}")) return null; // ids go into the ESPN URL
        return cached(teams, league + "/" + id, () -> {
            JsonNode results = Espn.get(RESULTS.formatted(code, id), Espn.JSON::readTree);
            JsonNode fixtures = Espn.get(FIXTURES.formatted(code, id), Espn.JSON::readTree);
            JsonNode team = results.path("team");
            Standing standing = matches.table(league, null).groups().stream().flatMap(g -> g.rows().stream())
                    .filter(r -> id.equals(r.teamId())).findFirst().orElse(null);
            List<Match> played = events(league, results).stream().filter(MatchController::played)
                    .sorted(Comparator.comparing(Match::date, Comparator.nullsLast(Comparator.reverseOrder()))).toList();
            List<Match> next = events(league, fixtures).stream().filter(m -> !m.state().equals("post"))
                    .sorted(Comparator.comparing(Match::date, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
            String name = team.path("displayName").asString("");
            var page = new TeamPage(id, name.isBlank() && standing != null ? standing.team() : name,
                    Espn.https(team.path("logo").asString("")), league, standing, next, played);
            // A team page only changes when one of its games ends.
            return new Cached<>(page, Instant.now().plus(Duration.ofMinutes(10)));
        });
    }

    private static List<Match> events(String league, JsonNode root) {
        return root.path("events").valueStream().map(e -> MatchService.match(league, e)).filter(Objects::nonNull).toList();
    }

    // ---------- Top scorers ----------

    public Leaders leaders(String league) {
        return leaders.getOrDefault(league, new Leaders(List.of(), List.of()));
    }

    // Scorers change only when games end; ESPN's answer is large (~600 KB per league), so every 30 min.
    @Scheduled(fixedDelayString = "${matches.scorers-ms:1800000}", initialDelay = 20_000)
    public void refreshLeaders() {
        MatchService.LEAGUES.forEach((league, code) -> {
            try {
                leaders.put(league, Espn.get(LEADERS.formatted(code), DetailService::parseLeaders));
            } catch (Exception e) {
                log.warn("Falha ao atualizar a artilharia de {}: {}", league, e.toString());
            }
        });
    }

    static Leaders parseLeaders(InputStream json) {
        List<Scorer> goals = List.of(), assists = List.of();
        for (JsonNode stat : Espn.JSON.readTree(json).path("stats")) {
            List<Scorer> top = new ArrayList<>();
            for (JsonNode l : stat.path("leaders")) {
                if (top.size() == TOP) break;
                JsonNode a = l.path("athlete"), team = a.path("team");
                int played = 0;
                for (JsonNode s : a.path("statistics")) if (s.path("name").asString("").equals("appearances")) played = s.path("value").asInt(0);
                top.add(new Scorer(a.path("displayName").asString(""), team.path("displayName").asString(""), team.path("id").asString(""),
                        Espn.https(team.path("logos").path(0).path("href").asString("")), l.path("value").asInt(0), played));
            }
            switch (stat.path("name").asString("")) {
                case "goalsLeaders" -> goals = top;
                case "assistsLeaders" -> assists = top;
                default -> { }
            }
        }
        return new Leaders(goals, assists);
    }

    // ---------- Knockout brackets ----------

    public Bracket bracket(String league) {
        return brackets.get(league);
    }

    // Ties only change on match days; one call per cup (the whole year's games) every 30 min.
    @Scheduled(fixedDelayString = "${matches.brackets-ms:1800000}", initialDelay = 30_000)
    public void refreshBrackets() {
        int year = Year.now(BRASILIA).getValue();
        for (String cup : CUPS) {
            try {
                String code = MatchService.LEAGUES.get(cup);
                boolean twoYears = cup.equals("Champions League");
                Bracket b = Espn.get(YEAR.formatted(code, year), body -> parseBracket(twoYears, body));
                // Early in the year (or a European season still in its league phase) there is no knockout yet:
                // show last year's.
                if (b.rounds().isEmpty()) b = Espn.get(YEAR.formatted(code, year - 1), body -> parseBracket(twoYears, body));
                brackets.put(cup, b);
            } catch (Exception e) {
                log.warn("Falha ao atualizar o chaveamento de {}: {}", cup, e.toString());
            }
        }
    }

    static Bracket parseBracket(boolean twoYears, InputStream json) {
        Map<String, Map<String, List<JsonNode>>> byPhase = new LinkedHashMap<>();
        PHASES.keySet().forEach(p -> byPhase.put(p, new LinkedHashMap<>()));
        String season = "";
        for (JsonNode e : Espn.JSON.readTree(json).path("events")) {
            var ties = byPhase.get(e.path("season").path("slug").asString(""));
            if (ties == null) continue;
            List<String> ids = new ArrayList<>();
            for (JsonNode c : e.path("competitions").path(0).path("competitors")) ids.add(c.path("team").path("id").asString(""));
            if (ids.size() != 2) continue;
            ids.sort(null); // the same pair of teams is the same tie, whoever plays at home
            ties.computeIfAbsent(String.join("-", ids), k -> new ArrayList<>()).add(e);
            int y = e.path("season").path("year").asInt(0);
            // European seasons span two years (2025/26); South American ones are the calendar year.
            if (season.isEmpty() && y > 0) season = twoYears ? y + "/" + String.format("%02d", (y + 1) % 100) : String.valueOf(y);
        }
        List<Round> rounds = new ArrayList<>();
        byPhase.forEach((phase, ties) -> {
            if (ties.isEmpty()) return;
            List<Tie> list = new ArrayList<>();
            for (List<JsonNode> legs : ties.values()) list.add(tie(legs));
            list.sort(Comparator.comparing((Tie t) -> t.legs().getFirst().date(), Comparator.nullsLast(Comparator.naturalOrder())));
            rounds.add(new Round(PHASES.get(phase), list));
        });
        return new Bracket(season, rounds);
    }

    private static Tie tie(List<JsonNode> games) {
        games.sort(Comparator.comparing(g -> g.path("date").asString("")));
        Match.Side a = null, b = null;
        List<Leg> legs = new ArrayList<>();
        int aggA = 0, aggB = 0;
        boolean anyPlayed = false;
        Integer pensA = null, pensB = null;
        String winner = null;
        for (JsonNode g : games) {
            JsonNode comp = g.path("competitions").path(0);
            String h = "", hs = "", aw = "", as = "", hId = "";
            for (JsonNode c : comp.path("competitors")) {
                JsonNode team = c.path("team");
                var side = new Match.Side(team.path("id").asString(""), team.path("shortDisplayName").asString("").strip(),
                        Espn.https(team.path("logo").asString("")), "");
                if (a == null) a = side; else if (b == null && !side.id().equals(a.id())) b = side;
                String score = c.path("score").asString("");
                if (c.path("homeAway").asString("").equals("home")) { h = side.name(); hs = score; hId = side.id(); }
                else { aw = side.name(); as = score; }
                if (c.has("shootoutScore")) {
                    if (side.id().equals(a.id())) pensA = c.path("shootoutScore").asInt(0); else pensB = c.path("shootoutScore").asInt(0);
                }
            }
            JsonNode status = g.path("status").isMissingNode() ? comp.path("status") : g.path("status");
            String state = status.path("type").path("state").asString("");
            if (!state.equals("pre")) {
                anyPlayed = true;
                int homeGoals = parse(hs), awayGoals = parse(as);
                boolean homeIsA = hId.equals(a.id());
                aggA += homeIsA ? homeGoals : awayGoals;
                aggB += homeIsA ? awayGoals : homeGoals;
            }
            legs.add(new Leg(g.path("id").asString(""), Espn.date(g.path("date").asString("")), h, hs, aw, as, state,
                    status.path("type").path("shortDetail").asString("")));
            // Decided: the series says who went through (two legs) or the single game has a winner (final).
            JsonNode series = comp.path("series");
            for (JsonNode c : series.isMissingNode() ? comp.path("competitors") : series.path("competitors"))
                if (c.path("winner").asBoolean(false) && (series.isMissingNode() ? state.equals("post") : series.path("completed").asBoolean(false)))
                    winner = c.path("id").asString(c.path("team").path("id").asString(""));
        }
        return new Tie(a, b, legs, anyPlayed ? aggA : null, anyPlayed ? aggB : null, pensA, pensB, winner);
    }

    private static int parse(String goals) {
        try {
            return Integer.parseInt(goals);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------- cache ----------

    private interface Loader<T> {
        Cached<T> load() throws Exception;
    }

    // shortcut: two visitors opening the same expired page at once both call ESPN; fine at this traffic,
    // add a per-key lock if a hot live game ever shows up as a burst of ESPN calls.
    private <T> T cached(Map<String, Cached<T>> cache, String key, Loader<T> loader) {
        Cached<T> hit = cache.get(key);
        if (hit != null && hit.until().isAfter(Instant.now())) return hit.value();
        try {
            Cached<T> fresh = loader.load();
            if (cache.size() >= MAX_CACHED) cache.clear();
            cache.put(key, fresh);
            return fresh.value();
        } catch (Exception e) {
            log.warn("Falha ao ler {} da ESPN: {}", key, e.toString());
            return hit == null ? null : hit.value(); // ESPN down: the last good copy beats an error page
        }
    }
}
