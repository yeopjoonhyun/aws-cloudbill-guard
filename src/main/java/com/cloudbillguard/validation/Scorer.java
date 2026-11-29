package com.cloudbillguard.validation;

import com.cloudbillguard.fakedata.FakeDataGenerator;
import com.cloudbillguard.ingest.CsvLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 시드마다 가짜 데이터 생성 → 적재 → 검증 → 정답지와 채점을 반복하고, 규칙별 탐지율·오탐 수·처리 시간을 표로 낸다.
 * README에 쓰는 숫자는 모두 이 명령의 출력이다. 실행: ./gradlew bootRun --args="score --seeds 41-60"
 */
@Component
public class Scorer {

	/**
	 * 규칙과 정답지 오류 종류의 짝, 그리고 "같은 문제"로 볼 조건.
	 * windowDays: 정답 날짜부터 며칠 안에 걸리면 맞힌 것으로 볼지 (A1은 급증 3일 중 아무 날이나).
	 *   -1이면 날짜를 보지 않는다 (R4는 리소스 하나가 달마다 따로 걸리므로 계정·리소스만 맞으면 된다)
	 * sameFirstWord: 정답 note와 규칙 detail의 첫 단어(서비스 이름)까지 같아야 하는지
	 */
	record Spec(String rule, String errorType, int windowDays, boolean sameFirstWord) {}

	static final List<Spec> SPECS = List.of(
			new Spec("R0", "INVOICE_MISMATCH", 0, false),
			new Spec("R1", "DUPLICATE", 0, false),
			new Spec("R2", "MISSING_DAY", 0, false),
			new Spec("R3", "RATE_MISMATCH", 0, false),
			new Spec("R4", "UNTAGGED", -1, false),
			new Spec("R5", "CREDIT_ERROR", 0, true),
			new Spec("A1", "SPIKE", 2, true));

	// 정답 하나(p)와 발견 하나(f)가 같은 문제인가. 정답에 리소스가 있으면 리소스도 같아야 한다
	private static final String MATCH = """
			f.account_id = p.account_id
			AND (:window < 0 OR f.usage_date BETWEEN p.usage_date AND p.usage_date + INTERVAL :window DAY)
			AND (p.resource_id IS NULL OR f.resource_id = p.resource_id)
			AND (:firstWord = FALSE OR SUBSTRING_INDEX(f.detail, ' ', 1) = SUBSTRING_INDEX(p.note, ' ', 1))""";

	private static final String SCORE_SQL = """
			SELECT
			  (SELECT COUNT(*) FROM planted_error p WHERE p.seed = :seed AND p.error_type = :type) AS planted,
			  (SELECT COUNT(*) FROM planted_error p WHERE p.seed = :seed AND p.error_type = :type
			     AND EXISTS (SELECT 1 FROM validation_finding f WHERE f.run_id = :run AND f.rule_code = :rule AND %1$s)) AS caught,
			  (SELECT COUNT(*) FROM validation_finding f WHERE f.run_id = :run AND f.rule_code = :rule
			     AND NOT EXISTS (SELECT 1 FROM planted_error p WHERE p.seed = :seed AND p.error_type = :type AND %1$s)) AS false_pos
			""".formatted(MATCH);

	/** 한 규칙의 채점 결과 */
	public record Score(int planted, int caught, int falsePositives) {}

	private final CsvLoader loader;
	private final Validator validator;
	private final JdbcTemplate jdbc;
	private final NamedParameterJdbcTemplate named;

	public Scorer(CsvLoader loader, Validator validator, JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
		this.loader = loader;
		this.validator = validator;
		this.jdbc = jdbc;
		this.named = named;
	}

	/** 지금 DB에 들어 있는 시드 하나와 검증 실행 하나를 채점한다. */
	public Map<String, Score> score(long seed, long runId) {
		Map<String, Score> result = new LinkedHashMap<>();
		for (Spec s : SPECS) {
			Map<String, Object> params = Map.of("seed", seed, "type", s.errorType(), "run", runId, "rule", s.rule(),
					"window", s.windowDays(), "firstWord", s.sameFirstWord());
			result.put(s.rule(), named.queryForObject(SCORE_SQL, params, (rs, i) ->
					new Score(rs.getInt("planted"), rs.getInt("caught"), rs.getInt("false_pos"))));
		}
		return result;
	}

	/** 시드 여러 개를 돌려서 규칙별 합계와 처리 시간을 출력한다. */
	public void run(long firstSeed, long lastSeed, int accounts) throws IOException {
		Map<String, int[]> totals = new LinkedHashMap<>(); // 규칙 → {심은 수, 찾은 수, 오탐}
		List<Long> loadMs = new ArrayList<>(), validateMs = new ArrayList<>(), rows = new ArrayList<>();
		for (long seed = firstSeed; seed <= lastSeed; seed++) {
			Path dir = Files.createTempDirectory("cloudbill-score-");
			try {
				FakeDataGenerator.generate(seed, accounts, YearMonth.of(2026, 9), 3,
						FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS), dir);
				long t = System.currentTimeMillis();
				loader.loadFake(dir, seed);
				loadMs.add(System.currentTimeMillis() - t);
			} finally { // 계정 수가 많으면 CSV가 수백 MB라서 바로 지운다
				try (var files = Files.list(dir)) {
					for (Path f : files.toList()) Files.delete(f);
				}
				Files.delete(dir);
			}
			long runId = validator.validate();
			Map<String, Object> run = jdbc.queryForMap("SELECT duration_ms, rows_scanned FROM validation_run WHERE id = ?", runId);
			validateMs.add(((Number) run.get("duration_ms")).longValue());
			rows.add(((Number) run.get("rows_scanned")).longValue());
			score(seed, runId).forEach((rule, s) -> {
				int[] a = totals.computeIfAbsent(rule, k -> new int[3]);
				a[0] += s.planted(); a[1] += s.caught(); a[2] += s.falsePositives();
			});
		}

		long seeds = lastSeed - firstSeed + 1;
		System.out.printf("%n## 탐지율 (시드 %d~%d, 고객 계정 %d개, 3개월)%n%n", firstSeed, lastSeed, accounts);
		System.out.println("| 규칙 | 찾은 수 / 심은 수 | 탐지율 | 오탐 (합계) | 오탐 (시드당) |");
		System.out.println("|---|---|---|---|---|");
		totals.forEach((rule, a) -> System.out.printf("| %s | %d / %d | %.0f%% | %d | %.1f |%n",
				rule, a[1], a[0], a[0] == 0 ? 0.0 : 100.0 * a[1] / a[0], a[2], (double) a[2] / seeds));
		System.out.printf("%n## 처리 시간 (시드 %d개의 중간값, 최소~최대)%n%n", seeds);
		System.out.println("| 청구 내역 행 수 | 적재 | 검증 (규칙 7개) |");
		System.out.println("|---|---|---|");
		System.out.printf("| %s | %s | %s |%n", summary(rows, "행"), summary(loadMs, "ms"), summary(validateMs, "ms"));
	}

	/** 중간값 (최소~최대) */
	private static String summary(List<Long> values, String unit) {
		List<Long> sorted = new ArrayList<>(values);
		Collections.sort(sorted);
		return "%,d%s (%,d~%,d)".formatted(sorted.get(sorted.size() / 2), unit, sorted.get(0), sorted.get(sorted.size() - 1));
	}
}
