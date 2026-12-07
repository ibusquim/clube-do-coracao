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

    /** live = true: items are games in progress; false: the next scheduled games. */
    public record MatchPage(Instant updatedAt, boolean live, int total, List<String> leagues, List<Match> items) {
    }

    @GetMapping("/api/jogos")
    public MatchPage list(@RequestParam(required = false) String q,
                          @RequestParam(required = false) String league,
                          @RequestParam(defaultValue = "0") int offset,
                          @RequestParam(defaultValue = "10") int limit) {
        String term = q == null ? "" : fold(q.strip());
        List<Match> mine = matches.matches().stream()
                .filter(m -> league == null || league.isBlank() || m.league().equals(league))
                .filter(m -> fold(m.home().name()).contains(term) || fold(m.away().name()).contains(term))
                .sorted(Comparator.comparing(Match::date, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        List<Match> live = mine.stream().filter(m -> m.state().equals("in")).toList();
        List<Match> items = live.isEmpty() ? mine.stream().filter(m -> m.state().equals("pre")).toList() : live;
        int from = Math.clamp(offset, 0, items.size());
        int to = Math.min(items.size(), from + Math.clamp(limit, 1, MAX_LIMIT));
        return new MatchPage(matches.updatedAt(), !live.isEmpty(), items.size(), matches.leagues(), items.subList(from, to));
    }

    // "gremio" finds "Grêmio".
    static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }
}
