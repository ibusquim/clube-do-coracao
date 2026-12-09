package br.com.clubedocoracao.news;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.text.Normalizer;
import java.time.Instant;
import java.util.List;

@RestController
public class NewsController {

    // Caps response size per request (bandwidth); see "Decisões de custo" in CLAUDE.md.
    static final int MAX_LIMIT = 50;

    private final NewsService news;

    public NewsController(NewsService news) {
        this.news = news;
    }

    public record NewsPage(Instant updatedAt, int total, List<String> sources, List<News> items) {
    }

    @GetMapping("/api/news")
    public NewsPage latest(@RequestParam(required = false) String source,
                           @RequestParam(required = false) String q,
                           @RequestParam(defaultValue = "0") int offset,
                           @RequestParam(defaultValue = "12") int limit) {
        List<News> all = news.latest();
        List<String> sources = all.stream().map(News::source).distinct().sorted().toList();
        String term = q == null ? "" : fold(q.strip());
        List<News> list = all.stream()
                .filter(n -> source == null || source.isBlank() || n.source().equals(source))
                // q: a team name; matches the title or summary ignoring accents ("gremio" finds "Grêmio").
                .filter(n -> term.isEmpty() || fold(n.title()).contains(term) || fold(n.summary()).contains(term))
                .toList();
        int from = Math.clamp(offset, 0, list.size());
        int to = Math.min(list.size(), from + Math.clamp(limit, 1, MAX_LIMIT));
        return new NewsPage(news.updatedAt(), list.size(), sources, list.subList(from, to));
    }

    private static String fold(String s) {
        return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase();
    }
}
