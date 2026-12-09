package br.com.clubedocoracao.matches;

/** One row of a league table, from ESPN standings. Goal difference is goalsFor - goalsAgainst. */
public record Standing(int rank, String team, String logo, int points, int played, int wins, int ties, int losses,
                       int goalsFor, int goalsAgainst) {
}
