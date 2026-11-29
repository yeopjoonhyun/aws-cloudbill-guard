package com.cloudbillguard.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.cloudbillguard.fakedata.FakeDataGenerator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** DB가 있어야 도는 테스트 (환경변수 DB_URL 등 필요). 1-5의 완료 기준을 확인한다. */
@SpringBootTest
class CsvLoaderTest {

	@Autowired CsvLoader loader;
	@Autowired JdbcTemplate jdbc;
	@TempDir Path dir;

	@Test
	void 같은_파일을_두번_넣어도_고친_파일을_넣어도_행수가_파일과_같다() throws Exception {
		Map<String, Integer> errors = FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS);
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, errors, dir);
		loader.loadFake(dir, 42);
		loader.loadFake(dir, 42);
		assertEquals(lines(dir.resolve("fake_cur_seed42.csv")), fakeRowsInDb());
		assertEquals(lines(dir.resolve("fake_answer_key_seed42.csv")), count("SELECT COUNT(*) FROM planted_error WHERE seed = 42"));

		// AWS가 같은 달 파일을 고쳐 보낸 상황: 중복이 빠져 행 수가 줄어든 파일
		errors.put("DUPLICATE", 0);
		Path fixed = dir.resolve("fixed");
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, errors, fixed);
		loader.loadCur(fixed.resolve("fake_cur_seed42.csv"));
		assertEquals(lines(fixed.resolve("fake_cur_seed42.csv")), fakeRowsInDb());
	}

	@Test
	void 계정_수를_줄여_다시_넣으면_예전_계정의_명세서가_남지_않는다() throws Exception {
		Map<String, Integer> errors = FakeDataGenerator.parseErrors(FakeDataGenerator.DEFAULT_ERRORS);
		FakeDataGenerator.generate(42, 6, YearMonth.of(2026, 9), 3, errors, dir.resolve("six"));
		loader.loadFake(dir.resolve("six"), 42);
		FakeDataGenerator.generate(42, 5, YearMonth.of(2026, 9), 3, errors, dir.resolve("five"));
		loader.loadFake(dir.resolve("five"), 42);
		assertEquals(lines(dir.resolve("five").resolve("fake_invoice_seed42.csv")), count("SELECT COUNT(*) FROM invoice"));
	}

	@Test
	void 따옴표로_감싼_칸_안의_쉼표는_나누지_않는다() {
		assertEquals(List.of("a", "{\"k\":\"v\",\"x\":1}", ""), CsvLoader.parseLine("a,\"{\"\"k\"\":\"\"v\"\",\"\"x\"\":1}\","));
	}

	private long fakeRowsInDb() {
		return count("SELECT COUNT(*) FROM billing_line_item WHERE bill_payer_account_id = '999900000000'");
	}

	private long count(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

	private static long lines(Path csv) throws Exception {
		try (var s = Files.lines(csv)) {
			return s.count() - 1; // 머리글 줄 제외
		}
	}
}
