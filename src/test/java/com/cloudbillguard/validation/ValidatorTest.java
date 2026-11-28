package com.cloudbillguard.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.cloudbillguard.fakedata.FakeDataGenerator;
import com.cloudbillguard.ingest.CsvLoader;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** DB가 있어야 도는 테스트. 규칙이 찾은 것을 정답지와 대조한다. */
@SpringBootTest
class ValidatorTest {

	@Autowired CsvLoader loader;
	@Autowired Validator validator;
	@Autowired JdbcTemplate jdbc;
	@TempDir Path dir;
	long runId;

	@BeforeEach
	void 가짜_데이터를_넣고_검증을_돌린다() throws Exception {
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3,
				FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS), dir);
		loader.loadFake(dir, 42);
		runId = validator.validate();
	}

	@Test
	void R0는_심어_둔_명세서_불일치만_정확한_차액으로_찾는다() {
		// 정답지: "계정|월" → 심어 둔 차액 (note 끝의 숫자, 예: "INV-2026-09-100000000005 차액 12.22")
		Map<String, BigDecimal> planted = new HashMap<>();
		jdbc.query("SELECT account_id, usage_date, note FROM planted_error WHERE seed = 42 AND error_type = 'INVOICE_MISMATCH'",
				rs -> {
					String note = rs.getString("note");
					planted.put(rs.getString("account_id") + "|" + rs.getDate("usage_date"),
							new BigDecimal(note.substring(note.lastIndexOf(' ') + 1)));
				});
		Map<String, BigDecimal> found = new HashMap<>();
		jdbc.query("SELECT account_id, usage_date, amount_impact FROM validation_finding WHERE run_id = ? AND rule_code = 'R0'",
				rs -> {
					found.put(rs.getString("account_id") + "|" + rs.getDate("usage_date"),
							rs.getBigDecimal("amount_impact").stripTrailingZeros());
				}, runId);
		planted.replaceAll((k, v) -> v.stripTrailingZeros());
		assertEquals(planted, found); // 놓친 것도, 잘못 걸어낸 것도 없어야 같다
	}

	@Test
	void 실행_기록에_시간과_행_수가_남는다() {
		Map<String, Object> run = jdbc.queryForMap("SELECT * FROM validation_run WHERE id = ?", runId);
		assertNotNull(run.get("duration_ms"));
		assertEquals(11143L, ((Number) run.get("rows_scanned")).longValue());
	}
}
