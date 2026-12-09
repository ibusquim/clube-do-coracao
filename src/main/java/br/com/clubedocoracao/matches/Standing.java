package br.com.clubedocoracao.matches;

/**
 * One row of a league table, from ESPN standings. Goal difference is goalsFor - goalsAgainst.
 * zone: where this position leads ("Libertadores", "Rebaixamento"...), or null.
 */
public record Standing(int rank, String teamId, String team, String logo, int points, int played, int wins, int ties, int losses,
                       int goalsFor, int goalsAgainst, String zone) {
}
