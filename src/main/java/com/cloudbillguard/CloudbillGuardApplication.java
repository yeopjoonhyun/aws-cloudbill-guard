package com.cloudbillguard;

import com.cloudbillguard.ai.AiSummary;
import com.cloudbillguard.fakedata.FakeDataGenerator;
import com.cloudbillguard.ingest.CsvLoader;
import com.cloudbillguard.report.MonthlyReport;
import com.cloudbillguard.validation.Scorer;
import com.cloudbillguard.validation.Validator;
import java.nio.file.Path;
import java.time.YearMonth;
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
	 *   ./gradlew bootRun --args="fake-data --seed 42"        data/에 가짜 CSV 5개 생성 (Gradle이 없는 컨테이너용, 로컬은 ./gradlew fakeData)
	 *   ./gradlew bootRun --args="load-fake --seed 42"        data/의 가짜 데이터 5개 적재
	 *   ./gradlew bootRun --args="load-cur 경로/파일.csv.gz"   실제 CUR 파일 하나 적재
	 *   ./gradlew bootRun --args="validate"                   검증 규칙 전부 실행
	 *   ./gradlew bootRun --args="report --month 2026-10"     월별 리포트 (data/reports/, --month를 빼면 가장 최근 달)
	 *   ./gradlew bootRun --args="ai-summary --month 2026-11"  비용 급증 AI 요약 + SQL 대조 (ANTHROPIC_API_KEY 필요, --dry-run이면 보낼 내용만)
	 *   ./gradlew bootRun --args="score --seeds 41-60"        가짜 데이터로 탐지율·처리 시간 측정 (--accounts 50 으로 규모 변경)
	 */
	@Bean
	CommandLineRunner commands(JdbcTemplate jdbc, CsvLoader loader, Validator validator, Scorer scorer, MonthlyReport report, AiSummary ai) {
		return args -> {
			// 시작할 때 DB에 한 번 물어봐서 접속이 되는지 확인한다. 안 되면 여기서 에러로 멈춘다.
			System.out.println("DB 연결 OK: MySQL " + jdbc.queryForObject("SELECT VERSION()", String.class));
			if (args.length == 0) return;
			List<String> a = List.of(args);
			switch (args[0]) {
				case "fake-data" -> FakeDataGenerator.main(a.subList(1, a.size()).toArray(String[]::new));
				case "load-fake" -> loader.loadFake(Path.of(option(a, "--dir", "data")), Long.parseLong(option(a, "--seed", "42")));
				case "load-cur" -> loader.loadCur(Path.of(args[1]));
				case "validate" -> validator.validate();
				case "report" -> {
					report.write(YearMonth.parse(option(a, "--month", latestMonth(jdbc))), Path.of(option(a, "--out", "data/reports")));
				}
				case "ai-summary" -> ai.run(YearMonth.parse(option(a, "--month", latestMonth(jdbc))),
						option(a, "--model", AiSummary.DEFAULT_MODEL), a.contains("--dry-run"),
						a.contains("--from") ? Path.of(option(a, "--from", "")) : null, Path.of(option(a, "--out", "data/reports")));
				case "score" -> {
					String[] seeds = option(a, "--seeds", "41-60").split("-"); // "41-60" 또는 "42"
					scorer.run(Long.parseLong(seeds[0]), Long.parseLong(seeds[seeds.length - 1]),
							Integer.parseInt(option(a, "--accounts", "5")));
				}
				default -> throw new IllegalArgumentException("모르는 명령: " + args[0] + " (fake-data, load-fake, load-cur, validate, report, ai-summary, score 중 하나)");
			}
		};
	}

	private static String latestMonth(JdbcTemplate jdbc) {
		return jdbc.queryForObject("SELECT DATE_FORMAT(MAX(bill_billing_period_start_date), '%Y-%m') FROM billing_line_item", String.class);
	}

	private static String option(List<String> args, String name, String fallback) {
		int i = args.indexOf(name);
		return i >= 0 && i + 1 < args.size() ? args.get(i + 1) : fallback;
	}

}
