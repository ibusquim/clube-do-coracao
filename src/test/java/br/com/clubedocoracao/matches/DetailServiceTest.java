package br.com.clubedocoracao.matches;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DetailServiceTest {

    private static InputStream json(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesMatchSummary() {
        var d = DetailService.parseSummary("Brasileirão", "9", json("""
                {"header":{"competitions":[{"date":"2026-12-06T19:00Z","status":{"type":{"state":"post","shortDetail":"FT"}},
                  "competitors":[{"homeAway":"home","score":"2","team":{"id":"1","shortDisplayName":"Flamengo ","logo":"https://a/1.png"}},
                                 {"homeAway":"away","score":"1","team":{"id":"2","shortDisplayName":"Vasco"}}]}]},
                 "keyEvents":[{"type":{"type":"kickoff"}},
                   {"type":{"type":"goal---header"},"clock":{"displayValue":"10'"},"team":{"id":"1"},
                    "participants":[{"athlete":{"displayName":"Pedro"}},{"athlete":{"displayName":"Arrascaeta"}}]},
                   {"type":{"type":"yellow-card"},"clock":{"displayValue":"20'"},"team":{"id":"2"},"participants":[{"athlete":{"displayName":"X"}}]}],
                 "boxscore":{"teams":[{"team":{"id":"1"},"statistics":[{"name":"possessionPct","displayValue":"60"}]},
                                      {"team":{"id":"2"},"statistics":[{"name":"possessionPct","displayValue":"40"}]}]},
                 "seasonseries":[{"type":"head-to-head","events":[{"id":"9"},{"id":"8","date":"2026-05-01T19:00Z",
                   "competitors":[{"homeAway":"home","score":"0","team":{"displayName":"Vasco"}},{"homeAway":"away","score":"0","team":{"displayName":"Flamengo"}}]}]}],
                 "commentary":[{"time":{"displayValue":"1'"},"text":"Começa"},{"time":{"displayValue":"90'"},"text":"Fim"}],
                 "gameInfo":{"attendance":60000,"venue":{"fullName":"Maracanã","address":{"city":"Rio"}}}}
                """));
        assertEquals("Flamengo", d.match().home().name());
        assertEquals("Maracanã", d.match().venue());
        assertEquals(60000, d.attendance());
        assertEquals(List.of(new DetailService.Event("goal", "10'", "home", "Pedro", "Arrascaeta"),
                new DetailService.Event("yellow", "20'", "away", "X", "")), d.events());
        assertEquals(List.of(new DetailService.Stat("Posse de bola", "60%", "40%")), d.stats());
        assertEquals(1, d.headToHead().size()); // the game itself is left out
        assertEquals("Fim", d.plays().getFirst().text()); // newest first
    }

    @Test
    void pairsKnockoutLegsIntoTies() {
        String leg = """
                {"id":"%s","date":"%s","season":{"year":2026,"slug":"final"},"status":{"type":{"state":"post"}},
                 "competitions":[{"competitors":[
                   {"homeAway":"home","score":"%s","team":{"id":"%s","shortDisplayName":"%s"}%s},
                   {"homeAway":"away","score":"%s","team":{"id":"%s","shortDisplayName":"%s"}%s}]%s}]}""";
        String ida = leg.formatted("1", "2026-11-01T22:00Z", "1", "10", "Grêmio", "", "0", "20", "Palmeiras", "", "");
        String volta = leg.formatted("2", "2026-11-08T22:00Z", "1", "20", "Palmeiras", ",\"shootoutScore\":4", "0", "10", "Grêmio",
                ",\"shootoutScore\":3", ",\"series\":{\"completed\":true,\"competitors\":[{\"id\":\"20\",\"winner\":true},{\"id\":\"10\",\"winner\":false}]}");
        var b = DetailService.parseBracket(false, json("{\"events\":[" + ida + "," + volta + ",{\"season\":{\"slug\":\"group-stage\"}}]}"));
        assertEquals("2026", b.season());
        assertEquals(1, b.rounds().size());
        var tie = b.rounds().getFirst().ties().getFirst();
        assertEquals("Final", b.rounds().getFirst().name());
        assertEquals(2, tie.legs().size());
        assertEquals(1, tie.aggA()); // Grêmio: 1 + 0
        assertEquals(1, tie.aggB());
        assertEquals(3, tie.pensA());
        assertEquals(4, tie.pensB());
        assertEquals("20", tie.winnerId());
    }

    @Test
    void mapsEventTypes() {
        assertEquals("own-goal", DetailService.eventType("own-goal"));
        assertEquals("goal", DetailService.eventType("goal---volley"));
        assertEquals("sub", DetailService.eventType("substitution"));
        assertNull(DetailService.eventType("halftime"));
    }
}
