package com.cloudbillguard.fakedata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** DB 없이 도는 테스트. 생성기가 지켜야 할 약속 세 가지를 확인한다. */
class FakeDataGeneratorTest {

	@TempDir Path dir;

	static final Map<String, Integer> ERRORS = FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS);

	@Test
	void 같은_시드면_파일이_완전히_같다() throws Exception {
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, ERRORS, dir.resolve("a"));
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, ERRORS, dir.resolve("b"));
		for (String f : List.of("fake_cur_seed42.csv", "fake_answer_key_seed42.csv", "fake_invoice_seed42.csv")) {
			assertEquals(-1, Files.mismatch(dir.resolve("a").resolve(f), dir.resolve("b").resolve(f)), f);
		}
	}

	@Test
	void 정답지에_요청한_개수만큼_오류가_기록된다() throws Exception {
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, ERRORS, dir);
		Map<String, Integer> counted = Files.readAllLines(dir.resolve("fake_answer_key_seed42.csv")).stream().skip(1)
				.collect(Collectors.toMap(l -> l.split(",")[1], l -> 1, Integer::sum));
		assertEquals(ERRORS, counted);
	}

	@Test
	void 명세서_총액은_심은_곳만_내역_합계와_다르다() throws Exception {
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, ERRORS, dir);
		Map<String, BigDecimal> lineSums = new HashMap<>();
		for (String line : Files.readAllLines(dir.resolve("fake_cur_seed42.csv")).stream().skip(1).toList()) {
			String[] c = line.split(",", 15); // 마지막 열(태그 JSON)에만 쉼표가 있다
			lineSums.merge(c[2], new BigDecimal(c[12]), BigDecimal::add);
		}
		long mismatched = Files.readAllLines(dir.resolve("fake_invoice_seed42.csv")).stream().skip(1)
				.map(l -> l.split(","))
				.filter(c -> new BigDecimal(c[3]).compareTo(lineSums.get(c[0])) != 0)
				.count();
		assertEquals((long) ERRORS.get("INVOICE_MISMATCH"), mismatched);
	}

	@Test
	void 계정이_100개를_넘어도_계정_ID는_12자리다() throws Exception {
		FakeDataGenerator.generate(1, 101, YearMonth.of(2026, 9), 2, Map.of(), dir);
		long wrong = Files.readAllLines(dir.resolve("fake_cur_seed1.csv")).stream().skip(1)
				.map(l -> l.split(",")[4]) // line_item_usage_account_id
				.filter(id -> id.length() != 12).count();
		assertEquals(0, wrong);
	}
}
