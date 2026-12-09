package br.com.clubedocoracao.matches;

import java.util.List;

/**
 * A league table for one season. year is ESPN's season year (2026 for "2026/27"); season is its label.
 * Most leagues have one group with no name; old Champions League seasons have 8 ("Grupo A"...).
 * seasons: this one and the ones before it that the page offers, newest first.
 */
public record LeagueTable(int year, String season, List<Group> groups, List<Season> seasons) {

    public record Group(String name, List<Standing> rows) {
    }

    public record Season(int year, String label) {
    }
}
