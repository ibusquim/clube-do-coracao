package br.com.clubedocoracao.news;

import java.time.Instant;

public record News(String title, String summary, String link, String image, String source, Instant publishedAt) {
}
