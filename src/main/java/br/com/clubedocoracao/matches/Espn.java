package br.com.clubedocoracao.matches;

import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

/** Free public ESPN API, no key (unofficial: may change without notice). Shared by the match services. */
final class Espn {

    static final String SITE = "https://site.api.espn.com/apis/site/v2/sports/soccer/";
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private Espn() {
    }

    static <T> T get(String url, Function<InputStream, T> parser) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "ClubeDoCoracao/1.0").build();
        var res = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
        boolean gzip = res.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent();
        try (InputStream body = gzip ? new GZIPInputStream(res.body()) : res.body()) { // ESPN sends gzip unasked
            return parser.apply(body);
        }
    }

    // Logo URLs end up in <img src>: accept only https.
    static String https(String url) {
        return url != null && url.startsWith("https://") ? url : null;
    }

    static Instant date(String s) {
        try {
            return OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant(); // ESPN omits seconds: "2026-12-03T00:30Z"
        } catch (Exception e) {
            return null;
        }
    }
}
