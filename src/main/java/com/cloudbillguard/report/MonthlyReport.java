package com.cloudbillguard.report;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 한 달치 정산 리포트를 마크다운으로 만든다. 발견 사항은 가장 최근 검증 실행(validation_run)의 결과를 쓴다.
 * 실행: ./gradlew bootRun --args="report --month 2026-10"
 */
@Component
public class MonthlyReport {

	/** 발견 사항을 성격별로 나눈다. R4는 틀린 돈이 아니라 주인을 모르는 돈이라 청구 오류와 섞지 않는다. */
	static final List<String[]> SECTIONS = List.of(
			new String[] {"청구 오류 의심", "R0,R1,R2,R3,R5", "고객에게 더 청구되거나(+) 덜 청구된(-) 금액"},
			new String[] {"비용 급증", "A1", "직전 7일 평균보다 늘어난 금액. 원인 확인이 필요하다"},
			new String[] {"배분할 수 없는 비용", "R4", "프로젝트 태그가 없어 어디에 넘길지 모르는 금액"});
	static final int MAX_ROWS = 20;

	private final JdbcTemplate jdbc;

	public MonthlyReport(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Path write(YearMonth month, Path outDir) throws IOException {
		Files.createDirectories(outDir);
		Path file = outDir.resolve("report-" + month + ".md");
		Files.writeString(file, build(month), StandardCharsets.UTF_8);
		System.out.println("리포트 작성: " + file);
		return file;
	}

	public String build(YearMonth month) {
		Long runId = jdbc.queryForObject("SELECT MAX(id) FROM validation_run", Long.class);
		if (runId == null) throw new IllegalStateException("검증 실행 기록이 없습니다. 먼저 validate를 실행하세요");
		LocalDate cur = month.atDay(1), prev = month.minusMonths(1).atDay(1);

		// 계정별: 이번 달·전월의 사용 금액, 크레딧, 순액
		Map<String, BigDecimal[]> accounts = new TreeMap<>(); // 계정 → {사용, 크레딧, 순액, 전월 순액}
		jdbc.query("""
				SELECT line_item_usage_account_id AS account, bill_billing_period_start_date AS period,
				       SUM(CASE WHEN line_item_line_item_type = 'Usage'  THEN line_item_unblended_cost ELSE 0 END) AS usage_cost,
				       SUM(CASE WHEN line_item_line_item_type = 'Credit' THEN line_item_unblended_cost ELSE 0 END) AS credit,
				       SUM(line_item_unblended_cost) AS net
				FROM billing_line_item
				WHERE bill_billing_period_start_date IN (?, ?)
				GROUP BY account, period""", rs -> {
			BigDecimal[] a = accounts.computeIfAbsent(rs.getString("account"), k -> zeros(4));
			if (rs.getObject("period", LocalDate.class).equals(cur)) {
				a[0] = rs.getBigDecimal("usage_cost");
				a[1] = rs.getBigDecimal("credit");
				a[2] = rs.getBigDecimal("net");
			} else {
				a[3] = rs.getBigDecimal("net");
			}
		}, cur, prev);
		accounts.values().removeIf(a -> a[0].signum() == 0 && a[2].signum() == 0); // 이번 달에 청구가 없는 계정

		// 서비스별: 이번 달·전월의 사용 금액 (크레딧은 계정 단위 약정이라 빼고 본다)
		Map<String, BigDecimal[]> services = new TreeMap<>(); // 서비스 → {이번 달, 전월}
		jdbc.query("""
				SELECT line_item_product_code AS product, bill_billing_period_start_date AS period,
				       SUM(line_item_unblended_cost) AS cost
				FROM billing_line_item
				WHERE line_item_line_item_type = 'Usage' AND bill_billing_period_start_date IN (?, ?)
				GROUP BY product, period""", rs -> {
			BigDecimal[] s = services.computeIfAbsent(rs.getString("product"), k -> zeros(2));
			s[rs.getObject("period", LocalDate.class).equals(cur) ? 0 : 1] = rs.getBigDecimal("cost");
		}, cur, prev);

		List<Map<String, Object>> findings = jdbc.queryForList("""
				SELECT rule_code, account_id, usage_date, resource_id, amount_impact, detail
				FROM validation_finding
				WHERE run_id = ? AND usage_date >= ? AND usage_date < ?
				ORDER BY ABS(amount_impact) DESC, rule_code, account_id, usage_date""",
				runId, cur, month.plusMonths(1).atDay(1));
		boolean fake = Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT COUNT(*) > 0 FROM billing_line_item
				WHERE bill_billing_period_start_date = ? AND source_file LIKE 'fake\\_%'""", Boolean.class, cur));

		BigDecimal[] total = zeros(4);
		accounts.values().forEach(a -> { for (int i = 0; i < 4; i++) total[i] = total[i].add(a[i]); });

		StringBuilder md = new StringBuilder();
		md.append("# ").append(month).append(" 정산 리포트\n\n");
		if (fake) md.append("> 가짜 데이터로 만든 리포트입니다. 계정, 리소스, 금액은 모두 지어낸 값입니다.\n\n");
		md.append("검증 실행 #").append(runId).append("의 결과입니다. 금액 단위는 USD입니다.\n\n");

		md.append("## 요약\n\n| 항목 | 금액 | 전월 대비 |\n| --- | ---: | ---: |\n");
		md.append(row("사용 금액", money(total[0]), "")).append(row("크레딧·할인", money(total[1]), ""));
		md.append(row("**순 청구액**", "**" + money(total[2]) + "**", change(total[2], total[3])));
		md.append("\n발견 사항 ").append(findings.size()).append("건: ");
		List<String> counts = new ArrayList<>();
		for (String[] s : SECTIONS) counts.add(s[0] + " " + inSection(findings, s[1]).size() + "건");
		md.append(String.join(", ", counts)).append("\n\n");

		md.append("## 고객 계정별\n\n| 계정 | 사용 금액 | 크레딧 | 순 청구액 | 전월 순 청구액 | 전월 대비 |\n| --- | ---: | ---: | ---: | ---: | ---: |\n");
		accounts.forEach((acc, a) -> md.append("| ").append(acc).append(" | ").append(money(a[0])).append(" | ").append(money(a[1]))
				.append(" | ").append(money(a[2])).append(" | ").append(money(a[3])).append(" | ").append(change(a[2], a[3])).append(" |\n"));

		md.append("\n## 서비스별 사용 금액\n\n| 서비스 | 이번 달 | 전월 | 전월 대비 |\n| --- | ---: | ---: | ---: |\n");
		services.entrySet().stream()
				.sorted(Comparator.comparing((Map.Entry<String, BigDecimal[]> e) -> e.getValue()[0]).reversed())
				.forEach(e -> md.append(row(e.getKey(), money(e.getValue()[0]), money(e.getValue()[1]), change(e.getValue()[0], e.getValue()[1]))));

		for (String[] s : SECTIONS) {
			List<Map<String, Object>> rows = inSection(findings, s[1]);
			md.append("\n## ").append(s[0]).append(" (").append(rows.size()).append("건)\n\n").append(s[2]).append(". 금액 영향이 큰 순서입니다.\n\n");
			if (rows.isEmpty()) {
				md.append("없음\n");
				continue;
			}
			md.append("| 규칙 | 계정 | 날짜 | 리소스 | 금액 영향 | 내용 |\n| --- | --- | --- | --- | ---: | --- |\n");
			rows.stream().limit(MAX_ROWS).forEach(f -> md.append("| ").append(f.get("rule_code")).append(" | ").append(f.get("account_id"))
					.append(" | ").append(f.get("usage_date")).append(" | ").append(f.get("resource_id") == null ? "" : "`" + f.get("resource_id") + "`")
					.append(" | ").append(signed((BigDecimal) f.get("amount_impact"))).append(" | ").append(f.get("detail")).append(" |\n"));
			if (rows.size() > MAX_ROWS) md.append("\n외 ").append(rows.size() - MAX_ROWS).append("건\n");
		}
		return md.toString();
	}

	private static List<Map<String, Object>> inSection(List<Map<String, Object>> findings, String rules) {
		List<String> codes = List.of(rules.split(","));
		return findings.stream().filter(f -> codes.contains((String) f.get("rule_code"))).toList();
	}

	/** 전월 대비 증감률. 전월이 0이면 "신규". */
	public static String change(BigDecimal now, BigDecimal before) {
		if (before.signum() == 0) return now.signum() == 0 ? "" : "신규";
		BigDecimal pct = now.subtract(before).multiply(BigDecimal.valueOf(100)).divide(before.abs(), 1, RoundingMode.HALF_UP);
		return (pct.signum() > 0 ? "+" : "") + pct + "%";
	}

	public static String money(BigDecimal v) {
		return String.format("%,.2f", v.setScale(2, RoundingMode.HALF_UP));
	}

	private static String signed(BigDecimal v) {
		return (v.signum() > 0 ? "+" : "") + money(v);
	}

	private static String row(String... cells) {
		return "| " + String.join(" | ", cells) + " |\n";
	}

	private static BigDecimal[] zeros(int n) {
		BigDecimal[] a = new BigDecimal[n];
		Arrays.fill(a, BigDecimal.ZERO);
		return a;
	}
}
