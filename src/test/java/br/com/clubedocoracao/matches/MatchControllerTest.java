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

        @Override
        public LeagueTable table(String league, Integer year) {
            var seasons = List.of(new LeagueTable.Season(2026, "2026"), new LeagueTable.Season(2025, "2025"));
            if (!league.equals("Brasileirão")) return new LeagueTable(0, "", List.of(), List.of());
            if (year != null && year == 2025)
                return new LeagueTable(2025, "2025", List.of(new LeagueTable.Group(null, List.of())), seasons);
            return new LeagueTable(2026, "2026", List.of(new LeagueTable.Group(null,
                    List.of(new Standing(1, "", "Flamengo", null, 82, 38, 24, 10, 4, 76, 33, "Libertadores")))), seasons);
        }
    });

    @Test
    void liveFirstThenUpcomingInDateOrder() {
        fake.addAll(List.of(
                game("post", T.minusSeconds(9000), "Santos", "Vasco"),
                game("pre", T.plusSeconds(7200), "Bahia", "Remo"),
                game("pre", T.plusSeconds(3600), "Grêmio", "Inter")));
        var upcoming = controller.list(null, null, null, 0, 10);
        assertFalse(upcoming.live());
        assertEquals(List.of("Grêmio", "Bahia"), upcoming.items().stream().map(m -> m.home().name()).toList());

        fake.add(game("in", T, "Palmeiras", "Grêmio"));
        var live = controller.list(null, null, null, 0, 10);
        assertTrue(live.live());
        assertEquals(List.of("Palmeiras", "Grêmio", "Bahia"), live.items().stream().map(m -> m.home().name()).toList());
    }

    @Test
    void resultsAreFinishedGamesNewestFirst() {
        fake.addAll(List.of(
                game("post", T.minusSeconds(90000), "Santos", "Vasco"),
                game("post", T.minusSeconds(9000), "Bahia", "Remo"),
                game("pre", T, "Grêmio", "Inter")));
        var results = controller.list(null, null, "resultados", 0, 10);
        assertEquals(List.of("Bahia", "Santos"), results.items().stream().map(m -> m.home().name()).toList());
        assertEquals(2, results.total());
    }

    @Test
    void searchIgnoresAccentsAndCaseAndLimitIsClamped() {
        fake.addAll(List.of(game("pre", T, "Grêmio", "Inter"), game("pre", T, "Bahia", "Remo")));
        assertEquals("Grêmio", controller.list(" GREMIO ", null, null, 0, 10).items().getFirst().home().name());
        assertEquals(1, controller.list("remo", null, null, 0, 10).items().size());
        assertEquals(0, controller.list("xyz", null, null, 0, 10).items().size());
        assertEquals(1, controller.list(null, null, null, 0, -5).items().size());
    }

    @Test
    void pages() {
        for (int i = 0; i < 5; i++) fake.add(game("pre", T.plusSeconds(i), "Time" + i, "X"));
        var second = controller.list(null, null, null, 2, 2);
        assertEquals(5, second.total());
        assertEquals(List.of("Time2", "Time3"), second.items().stream().map(m -> m.home().name()).toList());
        assertEquals(0, controller.list(null, null, null, 99, 2).items().size());
        assertEquals("Time0", controller.list(null, null, null, -3, 2).items().getFirst().home().name());
    }

    @Test
    void filtersByLeague() {
        fake.addAll(List.of(game("pre", T, "Grêmio", "Inter"), game("pre", T, "Arsenal", "Chelsea")));
        var page = controller.list(null, "Premier League", null, 0, 10);
        assertEquals(List.of("Arsenal"), page.items().stream().map(m -> m.home().name()).toList());
        assertEquals(List.of("Brasileirão", "Série B", "Copa do Brasil", "Libertadores", "Sul-Americana", "Premier League",
                "La Liga", "Serie A", "Bundesliga", "Ligue 1", "Champions League"), page.leagues());
        assertEquals(2, controller.list(null, "", null, 0, 10).items().size());
    }

    @Test
    void tableDefaultsToBrasileiraoAndSkipsTheCup() {
        var page = controller.table(null, null);
        assertEquals("Brasileirão", page.league());
        assertEquals("2026", page.season());
        assertEquals("Flamengo", page.groups().getFirst().rows().getFirst().team());
        assertTrue(page.leagues().contains("Copa do Brasil"));
        assertFalse(page.tables().contains("Copa do Brasil")); // knockout only: bracket, no table
        assertTrue(page.cups().contains("Copa do Brasil"));
        assertEquals(0, controller.table("Premier League", null).groups().size());
    }

    @Test
    void pastSeasonKeepsTheSeasonListAndHasNoForm() {
        fake.add(new Match("1", "Brasileirão", T, "post", "", "FT", new Match.Side("", "Flamengo", null, "1"),
                new Match.Side("", "Vasco", null, "0"), "", ""));
        assertFalse(controller.table(null, null).form().isEmpty());
        var past = controller.table("Brasileirão", 2025);
        assertEquals(2025, past.year());
        assertEquals(2, past.seasons().size());
        assertTrue(past.form().isEmpty());
    }

    @Test
    void formIsTheLastFiveLeagueResultsOldestFirst() {
        for (int i = 0; i < 6; i++) fake.add(scored(T.plusSeconds(i), "Grêmio", "Inter", i == 5 ? "0" : "2", "1"));
        fake.add(scored(T.plusSeconds(10), "Inter", "Grêmio", "1", "1"));
        fake.add(game("pre", T.plusSeconds(20), "Grêmio", "Inter")); // not played yet: ignored
        fake.add(new Match("adiado", "Brasileirão", T.plusSeconds(30), "post", "", "Postponed",
                new Match.Side("", "Grêmio", null, "0"), new Match.Side("", "Inter", null, "0"), "", "")); // never played: ignored
        var form = controller.form("Brasileirão");
        assertEquals(List.of("V", "V", "V", "D", "E"), form.get("Grêmio"));
        assertEquals(List.of("D", "D", "D", "V", "E"), form.get("Inter"));
        assertNull(controller.form("Premier League").get("Grêmio"));
    }

    private static Match scored(Instant date, String home, String away, String hs, String as) {
        return new Match(home + away + date, "Brasileirão", date, "post", "", "", new Match.Side("", home, null, hs),
                new Match.Side("", away, null, as), "", "");
    }
}
