package br.com.clubedocoracao.matches;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DetailController {

    private final DetailService details;

    public DetailController(DetailService details) {
        this.details = details;
    }

    @GetMapping("/api/jogos/{id}")
    public ResponseEntity<DetailService.MatchDetail> match(@PathVariable String id, @RequestParam String league) {
        return ResponseEntity.ofNullable(details.match(league, id));
    }

    @GetMapping("/api/times/{id}")
    public ResponseEntity<DetailService.TeamPage> team(@PathVariable String id, @RequestParam String league) {
        return ResponseEntity.ofNullable(details.team(league, id));
    }

    @GetMapping("/api/artilharia")
    public DetailService.Leaders leaders(@RequestParam String league) {
        return details.leaders(league);
    }

    @GetMapping("/api/chaveamento")
    public ResponseEntity<DetailService.Bracket> bracket(@RequestParam String league) {
        return ResponseEntity.ofNullable(details.bracket(league));
    }
}
