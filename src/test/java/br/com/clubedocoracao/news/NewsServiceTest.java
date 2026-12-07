package br.com.clubedocoracao.news;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class NewsServiceTest {

    private static ByteArrayInputStream xml(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesItemsImagesDatesAndSkipsBadLinks() throws Exception {
        var feed = """
                <?xml version='1.0' encoding='UTF-8'?>
                <rss xmlns:media="http://search.yahoo.com/mrss/" version="2.0"><channel>
                  <item><title>Palmeiras campeão</title><link>https://ge.globo.com/a</link>
                    <description><![CDATA[<img src="https://img/x.jpg" /><br />]]> Texto do resumo</description>
                    <media:content url="https://img/media.jpg" medium="image"/>
                    <pubDate>Mon, 07 Dec 2026 00:08:48 -0000</pubDate></item>
                  <item><title>ESPN</title><link>https://espn.com.br/b</link>
                    <description><![CDATA[<p>null<img src="https://img/desc.jpg"></p>]]></description>
                    <pubDate>Sun, 6 Dec 2026 20:27:10 EST</pubDate></item>
                  <item><title>NFL</title><link>https://ge.globo.com/futebol-americano/x</link></item>
                  <item><title>NBA</title><link>https://placar.com/esportes-americanos/x</link></item>
                  <item><title>XSS</title><link>javascript:alert(1)</link></item>
                </channel></rss>
                """;
        var items = NewsService.parse("ge", xml(feed));

        assertEquals(2, items.size());
        assertEquals("https://img/media.jpg", items.get(0).image());
        assertEquals("Texto do resumo", items.get(0).summary());
        assertEquals(Instant.parse("2026-12-07T00:08:48Z"), items.get(0).publishedAt());
        assertEquals("https://img/desc.jpg", items.get(1).image());
        assertEquals("", items.get(1).summary());
        assertEquals(Instant.parse("2026-12-06T23:27:10Z"), items.get(1).publishedAt());
    }

    @Test
    void rejectsDoctype() {
        var evil = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><rss><channel><item><title>&x;</title></item></channel></rss>";
        assertThrows(Exception.class, () -> NewsService.parse("x", xml(evil)));
    }
}
