package br.com.clubedocoracao.matches;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static br.com.clubedocoracao.matches.MatchServiceTest.game;
import static org.junit.jupiter.api.Assertions.*;

class MatchControllerTest {

    private static final Instant T = Instant.parse("2026-12-07T20:00:00Z");
    private final List<Match> fake = new ArrayList<>();

    private final MatchController controller = new MatchController(new MatchService() {
        @Override
        public List<Match> matches() {
            return fake;
        }
    });

    @Test
    void liveFirstOtherwiseUpcomingInDateOrder() {
        fake.addAll(List.of(
                game("post", T.minusSeconds(9000), "Santos", "Vasco"),
                game("pre", T.plusSeconds(7200), "Bahia", "Remo"),
                game("pre", T.plusSeconds(3600), "Grêmio", "Inter")));
        var upcoming = controller.list(null, null, 0, 10);
        assertFalse(upcoming.live());
        assertEquals(List.of("Grêmio", "Bahia"), upcoming.items().stream().map(m -> m.home().name()).toList());

        fake.add(game("in", T, "Palmeiras", "Grêmio"));
        var live = controller.list(null, null, 0, 10);
        assertTrue(live.live());
        assertEquals("Palmeiras", live.items().getFirst().home().name());
        assertEquals(1, live.items().size());
    }

    @Test
    void searchIgnoresAccentsAndCaseAndLimitIsClamped() {
        fake.addAll(List.of(game("pre", T, "Grêmio", "Inter"), game("pre", T, "Bahia", "Remo")));
        assertEquals("Grêmio", controller.list(" GREMIO ", null, 0, 10).items().getFirst().home().name());
        assertEquals(1, controller.list("remo", null, 0, 10).items().size());
        assertEquals(0, controller.list("xyz", null, 0, 10).items().size());
        assertEquals(1, controller.list(null, null, 0, -5).items().size());
    }

    @Test
    void pages() {
        for (int i = 0; i < 5; i++) fake.add(game("pre", T.plusSeconds(i), "Time" + i, "X"));
        var second = controller.list(null, null, 2, 2);
        assertEquals(5, second.total());
        assertEquals(List.of("Time2", "Time3"), second.items().stream().map(m -> m.home().name()).toList());
        assertEquals(0, controller.list(null, null, 99, 2).items().size());
        assertEquals("Time0", controller.list(null, null, -3, 2).items().getFirst().home().name());
    }

    @Test
    void filtersByLeague() {
        fake.addAll(List.of(game("pre", T, "Grêmio", "Inter"), game("pre", T, "Arsenal", "Chelsea")));
        var page = controller.list(null, "Premier League", 0, 10);
        assertEquals(List.of("Arsenal"), page.items().stream().map(m -> m.home().name()).toList());
        assertEquals(List.of("Brasileirão", "Copa do Brasil", "Premier League", "La Liga", "Serie A", "Bundesliga", "Ligue 1", "Champions League"), page.leagues());
        assertEquals(2, controller.list(null, "", 0, 10).items().size());
    }
}
