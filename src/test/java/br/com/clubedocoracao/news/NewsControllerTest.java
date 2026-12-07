package br.com.clubedocoracao.news;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NewsControllerTest {

    private final List<News> fake = IntStream.range(0, 30)
            .mapToObj(i -> new News("t" + i, "", "https://x/" + i, null, i % 3 == 0 ? "ge" : "ESPN", null))
            .toList();

    private final NewsController controller = new NewsController(new NewsService() {
        @Override
        public List<News> latest() {
            return fake;
        }
    });

    @Test
    void pagesFiltersAndClamps() {
        var first = controller.latest(null, 0, 12);
        assertEquals(30, first.total());
        assertEquals(List.of("ESPN", "ge"), first.sources());
        assertEquals("t0", first.items().getFirst().title());
        assertEquals(12, first.items().size());

        assertEquals(6, controller.latest(null, 24, 12).items().size());
        assertEquals(0, controller.latest(null, 999, 12).items().size());
        assertEquals(12, controller.latest(null, -5, 12).items().size());
        assertEquals(NewsController.MAX_LIMIT >= 30 ? 30 : NewsController.MAX_LIMIT, controller.latest(null, 0, 10_000).items().size());

        var ge = controller.latest("ge", 0, 50);
        assertEquals(10, ge.total());
        assertEquals("ge", ge.items().getFirst().source());
    }
}
