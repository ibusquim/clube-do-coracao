package br.com.clubedocoracao.matches;

import java.util.List;

/** A league table and its season ("2026", "2026/27"). */
public record LeagueTable(String season, List<Standing> rows) {
}
