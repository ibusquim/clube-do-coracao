package br.com.clubedocoracao;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ClubeDoCoracaoApplication {

	public static void main(String[] args) {
		SpringApplication.run(ClubeDoCoracaoApplication.class, args);
	}

}
