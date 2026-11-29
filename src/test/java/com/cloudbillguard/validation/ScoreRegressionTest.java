package com.cloudbillguard.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.cloudbillguard.fakedata.FakeDataGenerator;
import com.cloudbillguard.ingest.CsvLoader;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * README와 docs/measurement.md에 적은 탐지율·오탐 수가 그대로인지 확인한다 (회귀 검사).
 * 규칙을 고치다가 탐지율이 떨어지거나 오탐이 늘면 여기서 실패한다. CI에서 배포 전에 돈다.
 * 숫자를 일부러 바꿨다면(규칙 개선) 이 기대값과 README를 함께 고친다.
 */
@SpringBootTest
class ScoreRegressionTest {

	@Autowired CsvLoader loader;
	@Autowired Validator validator;
	@Autowired Scorer scorer;
	@TempDir Path dir;

	/** 규칙 → [심은 수, 찾은 수, 오탐], 시드 41~60 합계 (2026-11-28 측정) */
	static final Map<String, String> EXPECTED = Map.of(
			"R0", "[60, 60, 0]",
			"R1", "[400, 400, 0]",
			"R2", "[200, 200, 0]",
			"R3", "[300, 300, 0]",
			"R4", "[100, 100, 0]",
			"R5", "[80, 80, 0]",
			"A1", "[60, 59, 16]");

	@Test
	void 시드41_60의_탐지율과_오탐은_README의_값과_같다() throws Exception {
		Map<String, int[]> totals = new LinkedHashMap<>();
		for (long seed = 41; seed <= 60; seed++) {
			Path d = dir.resolve("seed" + seed);
			FakeDataGenerator.generate(seed, 5, YearMonth.of(2026, 9), 3,
					FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS), d);
			loader.loadFake(d, seed);
			long runId = validator.validate();
			scorer.score(seed, runId).forEach((rule, s) -> {
				int[] a = totals.computeIfAbsent(rule, k -> new int[3]);
				a[0] += s.planted();
				a[1] += s.caught();
				a[2] += s.falsePositives();
			});
		}
		Map<String, String> actual = new LinkedHashMap<>();
		totals.forEach((rule, a) -> actual.put(rule, Arrays.toString(a)));
		assertEquals(EXPECTED, actual);
	}
}
