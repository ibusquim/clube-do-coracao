package br.com.clubedocoracao.matches;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
public class MatchController {

    // Caps response size per request (bandwidth); see "Decisões de custo" in CLAUDE.md.
    static final int MAX_LIMIT = 50;

    private final MatchService matches;

    public MatchController(MatchService matches) {
        this.matches = matches;
    }

    /** live = true: a game matching the filters is in progress (it comes first in the default view). */
    public record MatchPage(Instant updatedAt, boolean live, int total, List<String> leagues, List<Match> items) {
    }

    @GetMapping("/api/jogos")
    public MatchPage list(@RequestParam(required = false) String q,
                          @RequestParam(required = false) String league,
                          @RequestParam(required = false) String status,
                          @RequestParam(defaultValue = "0") int offset,
                          @RequestParam(defaultValue = "10") int limit) {
        String term = q == null ? "" : fold(q.strip());
        List<Match> mine = matches.matches().stream()
                .filter(m -> league == null || league.isBlank() || m.league().equals(league))
                .filter(m -> fold(m.home().name()).contains(term) || fold(m.away().name()).contains(term))
                .sorted(Comparator.comparing(Match::date, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        boolean live = mine.stream().anyMatch(m -> m.state().equals("in"));
        // "resultados": finished games, newest first. Otherwise live games, then the scheduled ones by kickoff.
        List<Match> items = "resultados".equals(status)
                ? mine.reversed().stream().filter(MatchController::played).toList()
                : mine.stream().filter(m -> !m.state().equals("post"))
                        .sorted(Comparator.comparing(m -> !m.state().equals("in"))).toList();
        int from = Math.clamp(offset, 0, items.size());
        int to = Math.min(items.size(), from + Math.clamp(limit, 1, MAX_LIMIT));
        return new MatchPage(matches.updatedAt(), live, items.size(), matches.leagues(), items.subList(from, to));
    }

    /** form: team -> its last 5 results in this league, oldest first: "V" win, "E" draw, "D" loss (current season only). */
    /** leagues: every competition; tables: those with a table; cups: those with a knockout bracket. */
    public record TablePage(String league, int year, String season, List<LeagueTable.Season> seasons, List<String> leagues,
                            List<String> tables, List<String> cups, List<LeagueTable.Group> groups,
                            Map<String, List<String>> form) {
    }

    /** League table; the first league (Brasileirão) when none is given. */
    @GetMapping("/api/tabelas")
    public TablePage table(@RequestParam(required = false) String league, @RequestParam(required = false) Integer season) {
        List<String> tables = matches.tableLeagues();
        String pick = league == null || league.isBlank() ? tables.getFirst() : league;
        LeagueTable current = matches.table(pick, null);
        LeagueTable t = matches.table(pick, season);
        // The season list always comes from the current table, so it stays the same while browsing old seasons.
        return new TablePage(pick, t.year(), t.season(), current.seasons(), matches.leagues(), tables, DetailService.CUPS, t.groups(),
                t.year() == current.year() ? form(pick) : Map.of());
    }

    // Built from the finished games already in memory (last month onwards): no extra ESPN call.
    // shortcut: a team with fewer than 5 games in that window (cup phases) shows fewer.
    Map<String, List<String>> form(String league) {
        Map<String, List<String>> form = new HashMap<>();
        matches.matches().stream()
                .filter(m -> m.league().equals(league) && played(m) && m.date() != null)
                .sorted(Comparator.comparing(Match::date).reversed())
                .forEach(m -> {
                    int h = goals(m.home()), a = goals(m.away());
                    if (h < 0 || a < 0) return;
                    add(form, m.home().name(), h > a ? "V" : h == a ? "E" : "D");
                    add(form, m.away().name(), a > h ? "V" : h == a ? "E" : "D");
                });
        form.values().forEach(Collections::reverse);
        return form;
    }

    private static void add(Map<String, List<String>> form, String team, String result) {
        List<String> last = form.computeIfAbsent(team, k -> new ArrayList<>());
        if (last.size() < 5) last.add(result);
    }

    // ESPN also marks postponed/canceled games as "post", with a 0-0 that never happened.
    static boolean played(Match m) {
        return m.state().equals("post") && !m.detail().toLowerCase().matches(".*(postponed|cancel|abandon|suspend).*");
    }

    private static int goals(Match.Side s) {
        try {
            return Integer.parseInt(s.score());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // "gremio" finds "Grêmio".
    static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }
}
