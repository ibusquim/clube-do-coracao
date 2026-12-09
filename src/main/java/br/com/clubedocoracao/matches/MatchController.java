package br.com.clubedocoracao.matches;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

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
                ? mine.reversed().stream().filter(m -> m.state().equals("post")).toList()
                : mine.stream().filter(m -> !m.state().equals("post"))
                        .sorted(Comparator.comparing(m -> !m.state().equals("in"))).toList();
        int from = Math.clamp(offset, 0, items.size());
        int to = Math.min(items.size(), from + Math.clamp(limit, 1, MAX_LIMIT));
        return new MatchPage(matches.updatedAt(), live, items.size(), matches.leagues(), items.subList(from, to));
    }

    public record TablePage(String league, String season, List<String> leagues, List<Standing> rows) {
    }

    /** League table; the first league (Brasileirão) when none is given. */
    @GetMapping("/api/tabelas")
    public TablePage table(@RequestParam(required = false) String league) {
        List<String> leagues = matches.tableLeagues();
        String pick = league == null || league.isBlank() ? leagues.getFirst() : league;
        LeagueTable t = matches.table(pick);
        return new TablePage(pick, t.season(), leagues, t.rows());
    }

    // "gremio" finds "Grêmio".
    static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }
}
