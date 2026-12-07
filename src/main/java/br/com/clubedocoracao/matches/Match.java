package br.com.clubedocoracao.matches;

import java.time.Instant;

/**
 * One game from the ESPN scoreboard. state: "pre" (scheduled), "in" (live) or "post" (finished).
 * clock is the match minute ("67'"); detail is ESPN's short status ("HT" at half time).
 */
public record Match(String id, String league, Instant date, String state, String clock, String detail,
                    Side home, Side away, String venue, String city) {

    public record Side(String name, String logo, String score) {
    }
}
