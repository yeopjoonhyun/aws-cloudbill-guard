package com.cloudbillguard.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 한 달의 비용 급증(A1) 발견 사항을 AI에 보낼 숫자 묶음으로 만든다.
 * 계정 ID는 "고객-N" 가명으로 바꾸고, 계정 번호가 들어 있는 리소스 ID는 보내지 않는다.
 * 여기서 만든 숫자(facts)가 AI 응답을 검증할 때의 정답이 된다.
 */
@Component
public class AnomalyContext {

	public record Day(LocalDate date, BigDecimal cost, int resources) {}

	/** 급증 하나. facts는 "이름 → 값"이고, AI는 이 이름 그대로 근거를 적어야 한다. */
	public record Finding(String ref, String alias, String accountId, String service, LocalDate date,
			Map<String, BigDecimal> facts) {}

	public record Context(List<Finding> findings, String prompt) {}

	private final JdbcTemplate jdbc;

	public AnomalyContext(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** maxFindings: 금액 영향이 큰 순서로 이만큼만 보낸다 (요청 크기 = 비용 상한) */
	public Context build(YearMonth month, int maxFindings) {
		Long runId = jdbc.queryForObject("SELECT MAX(id) FROM validation_run", Long.class);
		if (runId == null) throw new IllegalStateException("검증 실행 기록이 없습니다. 먼저 validate를 실행하세요");
		Integer total = jdbc.queryForObject("""
				SELECT COUNT(*) FROM validation_finding
				WHERE run_id = ? AND rule_code = 'A1' AND usage_date >= ? AND usage_date < ?""",
				Integer.class, runId, month.atDay(1), month.plusMonths(1).atDay(1));
		List<Map<String, Object>> rows = new ArrayList<>(jdbc.queryForList("""
				SELECT account_id, usage_date, SUBSTRING_INDEX(detail, ' ', 1) AS service
				FROM validation_finding
				WHERE run_id = ? AND rule_code = 'A1' AND usage_date >= ? AND usage_date < ?
				ORDER BY amount_impact DESC, usage_date, account_id
				LIMIT ?""", runId, month.atDay(1), month.plusMonths(1).atDay(1), maxFindings));
		rows.sort(Comparator.comparing((Map<String, Object> r) -> r.get("usage_date").toString())
				.thenComparing(r -> (String) r.get("account_id")));

		// 가명은 계정 번호 순서대로 붙인다 (같은 데이터면 같은 가명)
		Map<String, String> alias = new TreeMap<>();
		rows.forEach(r -> alias.put((String) r.get("account_id"), null));
		int n = 1;
		for (String acc : alias.keySet()) alias.put(acc, "고객-" + n++);

		List<Finding> findings = new ArrayList<>();
		StringBuilder prompt = new StringBuilder("## ").append(month).append(" 비용 급증 ").append(rows.size()).append("건");
		if (total > rows.size()) prompt.append(" (전체 ").append(total).append("건 중 증가액이 큰 순서)");
		prompt.append('\n');
		for (int i = 0; i < rows.size(); i++) {
			Map<String, Object> r = rows.get(i);
			String account = (String) r.get("account_id"), service = (String) r.get("service");
			LocalDate day = ((java.sql.Date) r.get("usage_date")).toLocalDate();
			Finding f = new Finding("F" + (i + 1), alias.get(account), account, service, day, facts(account, service, day));
			findings.add(f);
			prompt.append("\n### ").append(f.ref()).append(" · ").append(f.alias()).append(" · ").append(service).append(" · ").append(day).append('\n');
			f.facts().forEach((label, value) -> prompt.append("- ").append(label).append(": ").append(value.toPlainString()).append('\n'));
		}
		return new Context(findings, prompt.toString());
	}

	/** 그날 비용, 직전 7일 평균, 증가액, 리소스 수, 앞뒤 일별 비용. 값은 모두 소수 둘째 자리로 맞춘다. */
	private Map<String, BigDecimal> facts(String account, String service, LocalDate day) {
		List<Day> series = jdbc.query("""
				SELECT DATE(line_item_usage_start_date) AS d, SUM(line_item_unblended_cost) AS cost,
				       COUNT(DISTINCT line_item_resource_id) AS resources
				FROM billing_line_item
				WHERE line_item_line_item_type = 'Usage' AND line_item_usage_account_id = ? AND line_item_product_code = ?
				  AND line_item_usage_start_date >= ? AND line_item_usage_start_date < ?
				GROUP BY d ORDER BY d""",
				(rs, i) -> new Day(rs.getObject("d", LocalDate.class), rs.getBigDecimal("cost"), rs.getInt("resources")),
				account, service, day.minusDays(30), day.plusDays(3));
		int at = -1;
		for (int i = 0; i < series.size(); i++) if (series.get(i).date().equals(day)) at = i;
		if (at < 1) throw new IllegalStateException("급증 날짜의 비용 기록이 없습니다: " + account + " " + service + " " + day);

		// A1과 같은 정의: 그날 이전의 기록 7개(날짜가 아니라 행) 평균
		List<Day> prev = series.subList(Math.max(0, at - 7), at);
		BigDecimal avg = prev.stream().map(Day::cost).reduce(BigDecimal.ZERO, BigDecimal::add)
				.divide(BigDecimal.valueOf(prev.size()), 10, RoundingMode.HALF_UP);
		Day today = series.get(at);

		Map<String, BigDecimal> facts = new LinkedHashMap<>();
		facts.put("그날 비용", round(today.cost()));
		facts.put("직전 7일 평균", round(avg));
		facts.put("증가액", round(today.cost().subtract(avg)));
		facts.put("직전 7일 최대 리소스 수", BigDecimal.valueOf(prev.stream().mapToInt(Day::resources).max().orElse(0)));
		facts.put("그날 리소스 수", BigDecimal.valueOf(today.resources()));
		for (Day d : series) {
			if (!d.date().isBefore(day.minusDays(7)) && !d.date().isAfter(day.plusDays(2))) {
				facts.put(d.date() + " 비용", round(d.cost()));
			}
		}
		return facts;
	}

	private static BigDecimal round(BigDecimal v) {
		return v.setScale(2, RoundingMode.HALF_UP);
	}
}
