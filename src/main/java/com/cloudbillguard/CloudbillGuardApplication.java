package com.cloudbillguard;

import com.cloudbillguard.ingest.CsvLoader;
import com.cloudbillguard.validation.Validator;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootApplication
public class CloudbillGuardApplication {

	public static void main(String[] args) {
		SpringApplication.run(CloudbillGuardApplication.class, args);
	}

	/**
	 * 명령 예:
	 *   ./gradlew bootRun                                     DB 연결만 확인
	 *   ./gradlew bootRun --args="load-fake --seed 42"        data/의 가짜 데이터 5개 적재
	 *   ./gradlew bootRun --args="load-cur 경로/파일.csv.gz"   실제 CUR 파일 하나 적재
	 *   ./gradlew bootRun --args="validate"                   검증 규칙 전부 실행
	 */
	@Bean
	CommandLineRunner commands(JdbcTemplate jdbc, CsvLoader loader, Validator validator) {
		return args -> {
			// 시작할 때 DB에 한 번 물어봐서 접속이 되는지 확인한다. 안 되면 여기서 에러로 멈춘다.
			System.out.println("DB 연결 OK: MySQL " + jdbc.queryForObject("SELECT VERSION()", String.class));
			if (args.length == 0) return;
			List<String> a = List.of(args);
			switch (args[0]) {
				case "load-fake" -> loader.loadFake(Path.of(option(a, "--dir", "data")), Long.parseLong(option(a, "--seed", "42")));
				case "load-cur" -> loader.loadCur(Path.of(args[1]));
				case "validate" -> validator.validate();
				default -> throw new IllegalArgumentException("모르는 명령: " + args[0] + " (load-fake, load-cur, validate 중 하나)");
			}
		};
	}

	private static String option(List<String> args, String name, String fallback) {
		int i = args.indexOf(name);
		return i >= 0 && i + 1 < args.size() ? args.get(i + 1) : fallback;
	}

}
