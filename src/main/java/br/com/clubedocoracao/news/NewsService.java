package br.com.clubedocoracao.news;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

@Service
public class NewsService {

    private static final Logger log = LoggerFactory.getLogger(NewsService.class);
    private static final String MEDIA_NS = "http://search.yahoo.com/mrss/";
    // Mixed-sport feeds (ge, Placar) also carry NFL/NBA news.
    private static final Pattern NOT_SOCCER = Pattern.compile("/(futebol-americano|esportes-americanos)/");
    private static final Pattern IMG_SRC = Pattern.compile("<img[^>]+src=\"([^\"]+)\"");
    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter ZONE_NAME_DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss zzz", Locale.ENGLISH);

    // Free public RSS feeds, no API key needed.
    private static final Map<String, String> FEEDS = new LinkedHashMap<>();
    static {
        FEEDS.put("ge", "https://ge.globo.com/rss/ge/futebol/");
        FEEDS.put("ESPN", "https://www.espn.com.br/rss/futebol");
        FEEDS.put("Gazeta Esportiva", "https://www.gazetaesportiva.com/futebol/feed/");
        FEEDS.put("Trivela", "https://trivela.com.br/feed/");
        FEEDS.put("Metrópoles", "https://www.metropoles.com/esportes/futebol/feed");
        FEEDS.put("Placar", "https://www.placar.com.br/feed/");
    }

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    // Per-source cache: a feed that fails keeps its last good items.
    private final Map<String, List<News>> bySource = new ConcurrentHashMap<>();
    private volatile Instant updatedAt;

    public List<News> latest() {
        return bySource.values().stream().flatMap(List::stream)
                .sorted(Comparator.comparing(News::publishedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    @Scheduled(fixedDelayString = "${news.refresh-ms:120000}")
    public void refresh() {
        FEEDS.forEach((source, url) -> {
            try {
                var req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                        .header("User-Agent", "ClubeDoCoracao/1.0").build();
                var res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
                boolean gzip = res.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent();
                try (InputStream body = gzip ? new GZIPInputStream(res.body()) : res.body()) { // ge sends gzip unasked
                    bySource.put(source, parse(source, body));
                }
            } catch (Exception e) {
                log.warn("Falha ao atualizar feed {}: {}", source, e.toString());
            }
        });
        updatedAt = Instant.now();
    }

    static List<News> parse(String source, InputStream xml) throws Exception {
        var dbf = DocumentBuilderFactory.newInstance();
        // External XML: block DTDs/external entities (XXE).
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setNamespaceAware(true);
        NodeList items = dbf.newDocumentBuilder().parse(xml).getElementsByTagName("item");

        List<News> out = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < items.getLength(); i++) {
            var item = (Element) items.item(i);
            String link = text(item, "link");
            if (!isHttp(link) || NOT_SOCCER.matcher(link).find()) continue;
            String rawDesc = text(item, "description");
            out.add(new News(
                    text(item, "title").strip(),
                    summary(rawDesc),
                    link,
                    image(item, rawDesc),
                    source,
                    notFuture(date(text(item, "pubDate")), now)));
        }
        return out;
    }

    private static String text(Element parent, String tag) {
        var nodes = parent.getElementsByTagName(tag);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().strip();
    }

    private static boolean isHttp(String url) {
        return url != null && (url.startsWith("https://") || url.startsWith("http://"));
    }

    private static String image(Element item, String rawDesc) {
        for (String tag : new String[]{"content", "thumbnail"}) {
            var media = item.getElementsByTagNameNS(MEDIA_NS, tag);
            if (media.getLength() > 0) {
                String url = ((Element) media.item(0)).getAttribute("url");
                if (isHttp(url)) return url;
            }
        }
        var enclosure = item.getElementsByTagName("enclosure");
        if (enclosure.getLength() > 0) {
            String url = ((Element) enclosure.item(0)).getAttribute("url");
            if (isHttp(url)) return url;
        }
        Matcher m = IMG_SRC.matcher(rawDesc);
        return m.find() && isHttp(m.group(1)) && !m.group(1).contains("/emoji/") ? m.group(1) : null;
    }

    private static String summary(String rawDesc) {
        String plain = rawDesc.replaceAll("<[^>]*>", " ")
                .replaceAll("O post .*", "") // WordPress footer ("O post X apareceu primeiro em Y")
                .replaceAll("\\s+", " ").strip();
        if (plain.equals("null")) return ""; // ESPN sends the literal text "null" when there is no summary
        return plain.length() > 220 ? plain.substring(0, 217).strip() + "…" : plain;
    }

    // ESPN dates sometimes land in the future; clamp so they don't pin to the top forever.
    private static Instant notFuture(Instant d, Instant now) {
        return d != null && d.isAfter(now) ? now : d;
    }

    static Instant date(String s) {
        if (s.isBlank()) return null;
        try {
            return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (Exception e) {
            try {
                // shortcut: ESPN Brasil labels Brasília time as "EST"; revisit if another feed uses zone names correctly.
                return LocalDateTime.parse(s, ZONE_NAME_DATE).atZone(BRASILIA).toInstant();
            } catch (Exception ignored) {
                return null;
            }
        }
    }
}
