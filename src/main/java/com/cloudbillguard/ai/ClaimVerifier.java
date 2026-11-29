package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 응답을 믿지 않고 DB에서 계산한 값(AnomalyContext.Finding.facts)과 하나씩 대조한다.
 * 하나라도 틀린 항목은 불통과로 표시하고 리포트에서 뺀다. DB도 API도 쓰지 않는 순수한 로직이다.
 */
public final class ClaimVerifier {

	/** AI가 돌려줄 형식. 이 클래스에서 JSON 스키마가 만들어져 Claude 응답이 이 모양을 따르게 된다. */
	public record AiReport(List<AiItem> items) {}

	public record AiItem(
			@JsonPropertyDescription("급증 번호. 예: F1") String findingRef,
			@JsonPropertyDescription("주어진 고객 가명 그대로. 예: 고객-2") String customer,
			@JsonPropertyDescription("주어진 서비스 이름 그대로") String service,
			@JsonPropertyDescription("급증 날짜, YYYY-MM-DD") String date,
			@JsonPropertyDescription("한두 문장 요약. 숫자를 쓰지 않는다") String summary,
			@JsonPropertyDescription("원인 후보. 숫자를 쓰지 않는다") List<String> causeCandidates,
			@JsonPropertyDescription("사람이 확인할 항목. 숫자를 쓰지 않는다") List<String> checks,
			@JsonPropertyDescription("근거로 쓴 숫자. 이름과 값을 주어진 그대로") List<Evidence> evidence) {}

	public record Evidence(
			@JsonPropertyDescription("주어진 숫자 목록의 이름 그대로. 예: 증가액") String label,
			@JsonPropertyDescription("그 이름의 값 그대로") double value) {}

	/** 항목 하나의 검증 결과. problems가 비어 있으면 통과. */
	public record ItemResult(AiItem item, Finding finding, List<String> problems, int claims, int claimsOk) {
		public boolean passed() {
			return problems.isEmpty();
		}
	}

	public record Result(List<ItemResult> items, List<Finding> unanswered) {
		public long passedItems() {
			return items.stream().filter(ItemResult::passed).count();
		}

		public int claims() {
			return items.stream().mapToInt(ItemResult::claims).sum();
		}

		public int claimsOk() {
			return items.stream().mapToInt(ItemResult::claimsOk).sum();
		}
	}

	static final BigDecimal TOLERANCE = new BigDecimal("0.01");
	// 문장 속 숫자: 소수점이 있는 수, 또는 두 자리 이상 수 ("S3", "EC2", "7일"의 한 자리 숫자는 허용)
	static final Pattern NUMBER_IN_TEXT = Pattern.compile("\\d+\\.\\d+|\\d{2,}");

	private ClaimVerifier() {}

	public static Result verify(List<Finding> findings, AiReport report) {
		Map<String, Finding> byRef = new LinkedHashMap<>();
		findings.forEach(f -> byRef.put(f.ref(), f));
		Set<String> answered = new HashSet<>();
		List<ItemResult> results = new ArrayList<>();
		for (AiItem item : report.items() == null ? List.<AiItem>of() : report.items()) {
			Finding f = byRef.get(item.findingRef());
			if (f == null) {
				results.add(new ItemResult(item, null, List.of("없는 급증 번호: " + item.findingRef()), 1, 0));
				continue;
			}
			if (!answered.add(f.ref())) {
				results.add(new ItemResult(item, f, List.of("같은 급증에 두 번 답함: " + f.ref()), 1, 0));
				continue;
			}
			List<String> problems = new ArrayList<>();
			int claims = 0, ok = 0;
			for (String[] c : new String[][] {
					{"고객", f.alias(), item.customer()}, {"서비스", f.service(), item.service()}, {"날짜", f.date().toString(), item.date()}}) {
				claims++;
				if (c[1].equals(c[2])) ok++;
				else problems.add(c[0] + "가 다름: AI \"" + c[2] + "\", 실제 \"" + c[1] + "\"");
			}
			List<Evidence> evidence = item.evidence() == null ? List.of() : item.evidence();
			if (evidence.isEmpty()) problems.add("근거 숫자가 없음");
			for (Evidence e : evidence) {
				claims++;
				BigDecimal actual = f.facts().get(e.label());
				if (actual == null) {
					problems.add("받은 적 없는 숫자 이름: \"" + e.label() + "\" = " + e.value());
				} else if (BigDecimal.valueOf(e.value()).subtract(actual).abs().compareTo(TOLERANCE) > 0) {
					problems.add(e.label() + "가 다름: AI " + e.value() + ", 실제 " + actual.toPlainString());
				} else {
					ok++;
				}
			}
			List<String> texts = new ArrayList<>();
			texts.add(item.summary());
			if (item.causeCandidates() != null) texts.addAll(item.causeCandidates());
			if (item.checks() != null) texts.addAll(item.checks());
			for (String t : texts) {
				Matcher m = NUMBER_IN_TEXT.matcher(t == null ? "" : t);
				if (m.find()) problems.add("문장 안에 숫자가 있음 (근거와 대조할 수 없음): \"" + m.group() + "\" in \"" + t + "\"");
			}
			results.add(new ItemResult(item, f, problems, claims, ok));
		}
		List<Finding> unanswered = findings.stream().filter(f -> !answered.contains(f.ref())).toList();
		return new Result(results, unanswered);
	}
}
