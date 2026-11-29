package com.cloudbillguard.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.cloudbillguard.ai.ClaimVerifier.AiItem;
import com.cloudbillguard.ai.ClaimVerifier.AiReport;
import com.cloudbillguard.ai.ClaimVerifier.Evidence;
import com.cloudbillguard.ai.ClaimVerifier.Result;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** DB와 API 없이 도는 테스트. 일부러 틀린 AI 응답을 만들어 검증기가 잡아내는지 본다. */
class ClaimVerifierTest {

	// 시드 42의 11월 첫 급증과 같은 값
	static final Finding F1 = finding("F1", "고객-2", "AmazonCloudFront", "2026-11-05",
			Map.of("그날 비용", "94.75", "직전 7일 평균", "21.96", "증가액", "72.79"));
	static final Finding F2 = finding("F2", "고객-1", "AmazonS3", "2026-11-06",
			Map.of("그날 비용", "5.82", "직전 7일 평균", "0.90", "증가액", "4.92"));

	static AiItem good() {
		return new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05",
				"기존 배포의 전송량이 하루 사이에 크게 늘었습니다.",
				List.of("특정 콘텐츠로 트래픽이 몰렸을 가능성"), List.of("같은 날 접속 로그와 캐시 적중률 확인"),
				List.of(new Evidence("그날 비용", 94.75), new Evidence("증가액", 72.79)));
	}

	@Test
	void 정확한_응답은_통과한다() {
		Result r = ClaimVerifier.verify(List.of(F1), new AiReport(List.of(good())));
		assertEquals(1, r.passedItems());
		assertEquals(5, r.claims()); // 고객·서비스·날짜 3개 + 근거 숫자 2개
		assertEquals(5, r.claimsOk());
	}

	@Test
	void 금액을_틀리면_불통과다() {
		AiItem wrong = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(), List.of(),
				List.of(new Evidence("증가액", 75.00)));
		assertProblem(wrong, "증가액가 다름: AI 75.0, 실제 72.79");
	}

	@Test
	void 반올림_차이_1센트까지는_통과한다() {
		AiItem close = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(), List.of(),
				List.of(new Evidence("증가액", 72.80)));
		assertEquals(1, ClaimVerifier.verify(List.of(F1), new AiReport(List.of(close))).passedItems());
	}

	@Test
	void 서비스_이름을_틀리면_불통과다() {
		AiItem wrong = new AiItem("F1", "고객-2", "AmazonEC2", "2026-11-05", "요약", List.of(), List.of(),
				List.of(new Evidence("증가액", 72.79)));
		assertProblem(wrong, "서비스가 다름: AI \"AmazonEC2\", 실제 \"AmazonCloudFront\"");
	}

	@Test
	void 받은_적_없는_숫자를_지어내면_불통과다() {
		AiItem made = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(), List.of(),
				List.of(new Evidence("전월 평균", 30.0)));
		assertProblem(made, "받은 적 없는 숫자 이름: \"전월 평균\" = 30.0");
	}

	@Test
	void 문장_안에_숫자를_쓰면_불통과다() {
		AiItem numbers = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05",
				"비용이 4.3배로 늘었습니다.", List.of(), List.of(), List.of(new Evidence("증가액", 72.79)));
		assertProblem(numbers, "문장 안에 숫자가 있음 (근거와 대조할 수 없음): \"4.3\" in \"비용이 4.3배로 늘었습니다.\"");
	}

	@Test
	void 서비스_이름의_한_자리_숫자는_문장에_있어도_된다() {
		AiItem s3 = new AiItem("F2", "고객-1", "AmazonS3", "2026-11-06", "S3 저장 용량이 늘었습니다.", List.of("EC2 백업이 S3로 들어왔을 가능성"),
				List.of(), List.of(new Evidence("증가액", 4.92)));
		assertEquals(1, ClaimVerifier.verify(List.of(F2), new AiReport(List.of(s3))).passedItems());
	}

	@Test
	void 문장_속_날짜는_보낸_날짜면_통과한다() {
		// 첫 실제 호출에서 Haiku가 쓴 문장 그대로
		AiItem dated = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(),
				List.of("11월 5일 전후로 배포나 캐시 설정 변경 이력이 있는지 확인한다"), List.of(new Evidence("증가액", 72.79)));
		Result r = ClaimVerifier.verify(List.of(F1), new AiReport(List.of(dated)));
		assertEquals(1, r.passedItems());
		assertEquals(5, r.claimsOk()); // 고객·서비스·날짜 + 근거 1개 + 문장 속 날짜 1개
	}

	@Test
	void 문장_속_날짜가_보낸_적_없는_날이면_불통과다() {
		AiItem wrongDay = new AiItem("F1", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(),
				List.of("11월 20일에 배포 이력이 있는지 확인한다"), List.of(new Evidence("증가액", 72.79)));
		assertProblem(wrongDay, "받은 적 없는 날짜: \"11월 20일\" in \"11월 20일에 배포 이력이 있는지 확인한다\"");
	}

	@Test
	void 저장한_응답을_다시_읽으면_내용이_같다(@TempDir Path dir) throws Exception {
		// 처음에는 SDK 내부 변환기로 저장해서 "{ }"만 남았다. 다시 검증할 수 없게 되는 버그
		AiReport original = new AiReport(List.of(good()));
		Path file = dir.resolve("raw.json");
		AiSummary.save(original, file);
		assertEquals(original, AiSummary.load(file));
	}

	@Test
	void 항목이_없는_응답_파일은_에러로_멈춘다(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("empty.json");
		Files.writeString(file, "{ }");
		assertThrows(IllegalStateException.class, () -> AiSummary.load(file));
	}

	@Test
	void 없는_급증_번호와_빠진_급증을_잡는다() {
		AiItem ghost = new AiItem("F9", "고객-2", "AmazonCloudFront", "2026-11-05", "요약", List.of(), List.of(), List.of());
		Result r = ClaimVerifier.verify(List.of(F1, F2), new AiReport(List.of(good(), ghost)));
		assertEquals(1, r.passedItems());
		assertEquals(List.of("없는 급증 번호: F9"), r.items().get(1).problems());
		assertEquals(List.of(F2), r.unanswered());
	}

	private static void assertProblem(AiItem item, String expected) {
		Result r = ClaimVerifier.verify(List.of(F1), new AiReport(List.of(item)));
		assertEquals(0, r.passedItems());
		assertTrue(r.items().get(0).problems().contains(expected), () -> "실제 문제 목록: " + r.items().get(0).problems());
	}

	private static Finding finding(String ref, String alias, String service, String date, Map<String, String> facts) {
		Map<String, BigDecimal> f = new LinkedHashMap<>();
		facts.forEach((k, v) -> f.put(k, new BigDecimal(v)));
		return new Finding(ref, alias, "1000000000" + ref.substring(1).repeat(2), service, LocalDate.parse(date), f);
	}
}
