package br.com.clubedocoracao.matches;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

@Service
public class MatchService {

    private static final Logger log = LoggerFactory.getLogger(MatchService.class);
    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");
    // Free public ESPN API, no key (unofficial: may change without notice). dates=YYYYMM returns the whole month.
    private static final String SCOREBOARD = "https://site.api.espn.com/apis/site/v2/sports/soccer/bra.1/scoreboard?dates=";
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    // With no game live or about to start, ESPN is read only this often.
    private static final Duration IDLE = Duration.ofMinutes(10);
    private static final Duration KICKOFF_SOON = Duration.ofMinutes(15);
    // A "pre" game this far past kickoff was postponed: stop treating it as about to start.
    private static final Duration STALE = Duration.ofHours(3);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private volatile List<Match> matches = List.of();
    private volatile Instant updatedAt;

    public List<Match> matches() {
        return matches;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    // Ticks every 30 s but only calls ESPN when a game is live/near kickoff or IDLE has passed: cost is fixed, not per visitor.
    @Scheduled(fixedDelayString = "${matches.refresh-ms:30000}")
    public void refresh() {
        Instant now = Instant.now();
        if (updatedAt != null && !busy(matches, now) && updatedAt.isAfter(now.minus(IDLE))) return;
        try {
            var month = YearMonth.now(BRASILIA);
            List<Match> all = new ArrayList<>(fetch(month));
            all.addAll(fetch(month.plusMonths(1)));
            matches = List.copyOf(all);
            updatedAt = now;
        } catch (Exception e) {
            log.warn("Falha ao atualizar jogos: {}", e.toString()); // keeps the last good list
        }
    }

    static boolean busy(List<Match> list, Instant now) {
        return list.stream().anyMatch(m -> m.state().equals("in")
                || (m.state().equals("pre") && m.date() != null
                && m.date().isBefore(now.plus(KICKOFF_SOON)) && m.date().isAfter(now.minus(STALE))));
    }

    private List<Match> fetch(YearMonth month) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(SCOREBOARD + month.format(MONTH))).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "ClubeDoCoracao/1.0").build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
        boolean gzip = res.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent();
        try (InputStream body = gzip ? new GZIPInputStream(res.body()) : res.body()) { // ESPN sends gzip unasked
            return parse(body);
        }
    }

    static List<Match> parse(InputStream json) {
        List<Match> out = new ArrayList<>();
        for (JsonNode e : JSON.readTree(json).path("events")) {
            JsonNode game = e.path("competitions").path(0);
            Match.Side home = null, away = null;
            for (JsonNode c : game.path("competitors")) {
                var side = new Match.Side(c.path("team").path("shortDisplayName").asString(""),
                        https(c.path("team").path("logo").asString("")), c.path("score").asString(""));
                if (c.path("homeAway").asString("").equals("home")) home = side; else away = side;
            }
            if (home == null || away == null) continue;
            JsonNode status = e.path("status");
            out.add(new Match(e.path("id").asString(""), date(e.path("date").asString("")),
                    status.path("type").path("state").asString(""), status.path("displayClock").asString(""),
                    status.path("type").path("shortDetail").asString(""), home, away,
                    game.path("venue").path("fullName").asString(""),
                    game.path("venue").path("address").path("city").asString("")));
        }
        return out;
    }

    // Logo URLs end up in <img src>: accept only https.
    private static String https(String url) {
        return url.startsWith("https://") ? url : null;
    }

    private static Instant date(String s) {
        try {
            return OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant(); // ESPN omits seconds: "2026-12-03T00:30Z"
        } catch (Exception e) {
            return null;
        }
    }
}
