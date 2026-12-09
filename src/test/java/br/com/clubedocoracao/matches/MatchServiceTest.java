package br.com.clubedocoracao.matches;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MatchServiceTest {

    @Test
    void parsesEspnStandingsSortedByRank() {
        var json = """
                {"season":{"year":2026},"seasons":[{"year":2025,"seasonYears":"2025-26"},{"year":2026,"seasonYears":"2026-27"}],
                 "children":[{"standings":{"entries":[
                  {"team":{"shortDisplayName":"Palmeiras","logos":[{"href":"https://a.espncdn.com/pal.png"}]},
                   "stats":[{"name":"rank","value":2.0},{"name":"points","value":76.0},{"name":"gamesPlayed","value":38.0},
                            {"name":"pointsFor","value":60.0},{"name":"pointsAgainst","value":30.0}]},
                  {"team":{"shortDisplayName":"Flamengo","logos":[{"href":"http://x/fla.png"}]},
                   "stats":[{"name":"rank","value":1.0},{"name":"points","value":82.0},{"name":"wins","value":24.0}]}
                ]}}]}
                """;
        var table = MatchService.parseTable("La Liga", new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        var rows = table.groups().getFirst().rows();

        assertEquals(2026, table.year());
        assertEquals("2026/27", table.season());
        assertNull(table.groups().getFirst().name());
        assertEquals(List.of(new LeagueTable.Season(2026, "2026/27"), new LeagueTable.Season(2025, "2025/26")), table.seasons());

        assertEquals(List.of("Flamengo", "Palmeiras"), rows.stream().map(Standing::team).toList());
        assertEquals(82, rows.getFirst().points());
        assertEquals(24, rows.getFirst().wins());
        assertNull(rows.getFirst().logo());
        assertEquals(new Standing(2, "", "Palmeiras", "https://a.espncdn.com/pal.png", 76, 38, 0, 0, 0, 60, 30, null), rows.get(1));
    }

    @Test
    void oldChampionsLeagueSeasonsHaveGroups() {
        var json = """
                {"season":{"year":2016},"children":[
                  {"name":"GROUP A","standings":{"entries":[{"team":{"shortDisplayName":"PSG"},"stats":[{"name":"rank","value":1.0}]}]}},
                  {"name":"UEFA Champions League - Group B","standings":{"entries":[{"team":{"shortDisplayName":"Napoli"},"stats":[{"name":"rank","value":1.0}]}]}}]}
                """;
        var table = MatchService.parseTable("Champions League", new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of("Grupo A", "Grupo B"), table.groups().stream().map(LeagueTable.Group::name).toList());
        assertEquals("2016", table.season());
    }

    @Test
    void zonesFollowTheBrasileiraoRuleOrTranslateEspnNotes() {
        // 2026: Palmeiras won the Libertadores and the Copa do Brasil, both spots went down the table.
        assertEquals("Libertadores (campeão da Libertadores e da Copa do Brasil)", MatchService.zone("Brasileirão", 2026, 2, "Palmeiras", ""));
        assertEquals("Libertadores", MatchService.zone("Brasileirão", 2026, 6, "Athletico-PR", ""));
        assertEquals("Pré-Libertadores", MatchService.zone("Brasileirão", 2026, 8, "Bragantino", ""));
        assertEquals("Sul-Americana", MatchService.zone("Brasileirão", 2026, 14, "Vitória", ""));
        assertNull(MatchService.zone("Brasileirão", 2026, 16, "Grêmio", ""));
        assertEquals("Rebaixamento", MatchService.zone("Brasileirão", 2026, 17, "Botafogo", ""));
        // A season still running: base rule.
        assertEquals("Pré-Libertadores", MatchService.zone("Brasileirão", 2027, 5, "X", ""));
        assertNull(MatchService.zone("Brasileirão", 2027, 13, "X", ""));
        // Past seasons, by team: a title can put a team in outside the league spots.
        assertEquals("Libertadores (campeão da Copa do Brasil)", MatchService.zone("Brasileirão", 2018, 8, "Cruzeiro", ""));
        assertEquals("Pré-Libertadores", MatchService.zone("Brasileirão", 2018, 5, "São Paulo", ""));
        assertEquals("Sul-Americana", MatchService.zone("Brasileirão", 2021, 15, "Cuiabá", ""));
        assertNull(MatchService.zone("Brasileirão", 2021, 16, "Juventude", ""));
        assertEquals("Rebaixamento", MatchService.zone("Brasileirão", 2024, 17, "Athletico-PR", ""));
        assertNull(MatchService.zone("Brasileirão", 2010, 1, "X", "")); // older than the seasons offered
        assertEquals("Rebaixamento", MatchService.zone("Premier League", 2026, 18, "X", "Relegation"));
        assertEquals("Oitavas de final", MatchService.zone("Champions League", 2026, 1, "X", "Qualifies for round of 16"));
        assertEquals("Something new", MatchService.zone("La Liga", 2026, 5, "X", " Something new "));
        assertNull(MatchService.zone("La Liga", 2026, 10, "X", ""));
    }

    @Test
    void parsesEspnScoreboard() {
        var json = """
                {"events":[
                  {"id":"1","date":"2026-12-03T00:30Z",
                   "status":{"displayClock":"67'","type":{"state":"in","shortDetail":"67'"}},
                   "competitions":[{"venue":{"fullName":"Arena da Baixada","address":{"city":"Curitiba"}},
                     "competitors":[
                       {"homeAway":"away","score":"1","team":{"shortDisplayName":"São Paulo","logo":"https://a.espncdn.com/sp.png"}},
                       {"homeAway":"home","score":"2","team":{"shortDisplayName":"Athletico-PR","logo":"javascript:alert(1)"}}]}]},
                  {"id":"2","date":"bad","status":{},"competitions":[{"competitors":[]}]}
                ]}
                """;
        var list = MatchService.parse("Brasileirão", new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        assertEquals(1, list.size());
        var m = list.getFirst();
        assertEquals(Instant.parse("2026-12-03T00:30:00Z"), m.date());
        assertEquals("in", m.state());
        assertEquals("Brasileirão", m.league());
        assertEquals("67'", m.clock());
        assertEquals("Athletico-PR", m.home().name());
        assertNull(m.home().logo());
        assertEquals("2", m.home().score());
        assertEquals("São Paulo", m.away().name());
        assertEquals("https://a.espncdn.com/sp.png", m.away().logo());
        assertEquals("Arena da Baixada", m.venue());
        assertEquals("Curitiba", m.city());
    }

    @Test
    void busyOnlyWhenLiveOrNearKickoff() {
        Instant now = Instant.parse("2026-12-07T12:00:00Z");
        assertTrue(MatchService.busy(List.of(game("in", now.minus(Duration.ofHours(1)))), now));
        assertTrue(MatchService.busy(List.of(game("pre", now.plus(Duration.ofMinutes(10)))), now));
        assertFalse(MatchService.busy(List.of(game("pre", now.plus(Duration.ofHours(2)))), now));
        assertFalse(MatchService.busy(List.of(game("pre", now.minus(Duration.ofHours(5)))), now)); // postponed
        assertFalse(MatchService.busy(List.of(game("post", now)), now));
    }

    static Match game(String state, Instant date) {
        return game(state, date, "Grêmio", "Flamengo");
    }

    static Match game(String state, Instant date, String home, String away) {
        return new Match(home + away, home.equals("Arsenal") ? "Premier League" : "Brasileirão", date, state, "", "", new Match.Side("", home, null, "0"),
                new Match.Side("", away, null, "0"), "", "");
    }
}
