package com.cloudbillguard.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbillguard.fakedata.FakeDataGenerator;
import com.cloudbillguard.ai.AnomalyContext;
import com.cloudbillguard.ingest.CsvLoader;
import com.cloudbillguard.report.MonthlyReport;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
	@Autowired Scorer scorer;
	@Autowired MonthlyReport report;
	@Autowired AnomalyContext anomalyContext;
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
	void R1은_심어_둔_중복만_찾는다() {
		assertEquals(planted("DUPLICATE"), found("R1"));
	}

	@Test
	void R2는_심어_둔_누락_일자만_찾는다() {
		assertEquals(planted("MISSING_DAY"), found("R2"));
	}

	@Test
	void R3은_심어_둔_단가_오류만_찾고_월중_단가_변경은_정상으로_본다() {
		assertEquals(planted("RATE_MISMATCH"), found("R3"));
	}

	@Test
	void R4는_태그를_지운_리소스만_달별로_찾는다() {
		// R4는 리소스 × 월 단위라 한 리소스가 여러 달 걸린다. 리소스 목록과 금액 합계로 확인한다
		Set<String> plantedResources = new HashSet<>(jdbc.queryForList(
				"SELECT CONCAT(account_id, '|', resource_id) FROM planted_error WHERE seed = 42 AND error_type = 'UNTAGGED'", String.class));
		Set<String> foundResources = new HashSet<>(jdbc.queryForList(
				"SELECT CONCAT(account_id, '|', resource_id) FROM validation_finding WHERE run_id = ? AND rule_code = 'R4'", String.class, runId));
		assertEquals(plantedResources, foundResources);
		BigDecimal untaggedCost = jdbc.queryForObject("""
				SELECT SUM(line_item_unblended_cost) FROM billing_line_item
				WHERE line_item_line_item_type = 'Usage' AND resource_tags IS NULL""", BigDecimal.class);
		BigDecimal r4Total = jdbc.queryForObject(
				"SELECT SUM(amount_impact) FROM validation_finding WHERE run_id = ? AND rule_code = 'R4'", BigDecimal.class, runId);
		assertEquals(0, untaggedCost.compareTo(r4Total));
	}

	@Test
	void R5는_빠지거나_덜_들어간_크레딧만_찾는다() {
		// 정답지 note와 규칙 detail 모두 서비스 이름으로 시작한다 (예: "AmazonS3 크레딧 누락")
		Set<String> planted = new HashSet<>(jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', usage_date, '|', SUBSTRING_INDEX(note, ' ', 1)) FROM planted_error
				WHERE seed = 42 AND error_type = 'CREDIT_ERROR'""", String.class));
		List<String> found = jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', usage_date, '|', SUBSTRING_INDEX(detail, ' ', 1)) FROM validation_finding
				WHERE run_id = ? AND rule_code = 'R5'""", String.class, runId);
		assertEquals(planted.size(), found.size());
		assertEquals(planted, new HashSet<>(found));
	}

	@Test
	void A1은_시드42의_급증_3건을_첫날에_찾는다() {
		// 정답지 note와 규칙 detail 모두 서비스 이름으로 시작한다 (예: "AmazonS3 3일간 x6")
		// 이상 탐지는 다른 시드에서 오탐이 나올 수 있다 (시드 41~60 기준 20개 시드에 16건). 시드 42는 오탐 0건이다
		Set<String> planted = new HashSet<>(jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', usage_date, '|', SUBSTRING_INDEX(note, ' ', 1)) FROM planted_error
				WHERE seed = 42 AND error_type = 'SPIKE'""", String.class));
		List<String> found = jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', usage_date, '|', SUBSTRING_INDEX(detail, ' ', 1)) FROM validation_finding
				WHERE run_id = ? AND rule_code = 'A1'""", String.class, runId);
		assertEquals(planted.size(), found.size());
		assertEquals(planted, new HashSet<>(found));
	}

	@Test
	void 채점기는_시드42에서_모든_규칙이_전부_찾고_오탐_0이라고_낸다() {
		// 위 테스트들로 시드 42의 정답을 이미 확인했다. 채점기가 같은 결론을 내는지 본다
		scorer.score(42, runId).forEach((rule, s) -> {
			assertEquals(s.planted(), s.caught(), rule + " 찾은 수");
			assertEquals(0, s.falsePositives(), rule + " 오탐");
		});
		assertEquals(7, scorer.score(42, runId).size());
	}

	@Test
	void 월별_리포트의_순_청구액과_발견_사항_건수가_DB와_맞는다() {
		String md = report.build(YearMonth.of(2026, 11));
		BigDecimal net = jdbc.queryForObject(
				"SELECT SUM(line_item_unblended_cost) FROM billing_line_item WHERE bill_billing_period_start_date = '2026-11-01'", BigDecimal.class);
		assertTrue(md.contains("**" + MonthlyReport.money(net) + "**"), "순 청구액");
		// 시드 42의 급증 3건은 모두 11월이다
		assertTrue(md.contains("## 비용 급증 (3건)"), "급증 건수");
		long novemberFindings = jdbc.queryForObject("""
				SELECT COUNT(*) FROM validation_finding WHERE run_id = ? AND usage_date >= '2026-11-01' AND usage_date < '2026-12-01'""",
				Long.class, runId);
		assertTrue(md.contains("발견 사항 " + novemberFindings + "건"), "발견 사항 건수");
	}

	@Test
	void AI에_보낼_내용에는_실제_계정_번호와_리소스_ID가_없다() {
		AnomalyContext.Context ctx = anomalyContext.build(YearMonth.of(2026, 11), 10);
		assertEquals(3, ctx.findings().size()); // 시드 42의 11월 급증 3건
		assertTrue(!ctx.prompt().matches("(?s).*\\d{12}.*"), "12자리 계정 번호");
		assertTrue(!ctx.prompt().contains("arn:") && !ctx.prompt().contains("i-0"), "리소스 ID");
		assertTrue(ctx.prompt().contains("고객-1"), "가명");
		// 보낸 "증가액"은 A1 규칙이 기록한 금액 영향과 같아야 한다 (검증의 정답이 규칙과 어긋나면 안 된다)
		for (AnomalyContext.Finding f : ctx.findings()) {
			BigDecimal impact = jdbc.queryForObject("""
					SELECT amount_impact FROM validation_finding
					WHERE run_id = ? AND rule_code = 'A1' AND account_id = ? AND usage_date = ?""",
					BigDecimal.class, runId, f.accountId(), f.date());
			assertEquals(0, impact.setScale(2, java.math.RoundingMode.HALF_UP).compareTo(f.facts().get("증가액")), f.ref());
		}
	}

	@Test
	void AI에는_증가액이_큰_급증부터_정해진_건수만_보낸다() {
		AnomalyContext.Context ctx = anomalyContext.build(YearMonth.of(2026, 11), 2);
		assertEquals(2, ctx.findings().size());
		assertTrue(ctx.prompt().contains("(전체 3건 중 증가액이 큰 순서)"));
		// 시드 42의 11월 급증 증가액은 72.79, 7.91, 4.92 → 4.92(S3 11-06)가 빠져야 한다
		assertTrue(ctx.findings().stream().noneMatch(f -> f.date().toString().equals("2026-11-06")));
	}

	@Test
	void 전월_대비_증감률() {
		assertEquals("+10.0%", MonthlyReport.change(new BigDecimal("110"), new BigDecimal("100")));
		assertEquals("-25.0%", MonthlyReport.change(new BigDecimal("75"), new BigDecimal("100")));
		assertEquals("신규", MonthlyReport.change(new BigDecimal("5"), BigDecimal.ZERO));
	}

	/** 정답지의 "계정|리소스|날짜" 묶음 */
	private Set<String> planted(String errorType) {
		return new HashSet<>(jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', resource_id, '|', usage_date) FROM planted_error
				WHERE seed = 42 AND error_type = ?""", String.class, errorType));
	}

	/** 규칙이 찾은 "계정|리소스|날짜" 묶음. 같은 묶음을 두 번 걸어내면 개수가 달라져서 들킨다 */
	private Set<String> found(String rule) {
		List<String> keys = jdbc.queryForList("""
				SELECT CONCAT(account_id, '|', resource_id, '|', usage_date) FROM validation_finding
				WHERE run_id = ? AND rule_code = ?""", String.class, runId, rule);
		assertEquals(keys.size(), new HashSet<>(keys).size(), rule + "가 같은 문제를 두 번 걸어냈다");
		return new HashSet<>(keys);
	}

	@Test
	void 실행_기록에_시간과_행_수가_남는다() {
		Map<String, Object> run = jdbc.queryForMap("SELECT * FROM validation_run WHERE id = ?", runId);
		assertNotNull(run.get("duration_ms"));
		assertEquals(11143L, ((Number) run.get("rows_scanned")).longValue());
	}
}
