package com.cloudbillguard.validation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 검증을 한 번 실행한다. src/main/resources/rules/ 안의 SQL 파일이 규칙 하나씩이고, 파일 이름 순서대로 돈다.
 * 규칙 SQL은 "INSERT INTO validation_finding ... SELECT ?, ..." 모양이고, ?에는 실행 번호가 들어간다.
 */
@Component
public class Validator {

	private final JdbcTemplate jdbc;

	public Validator(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Transactional
	public long validate() throws IOException {
		long started = System.currentTimeMillis();
		jdbc.update("INSERT INTO validation_run (started_at) VALUES (NOW(3))");
		long runId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);

		Resource[] rules = new PathMatchingResourcePatternResolver().getResources("classpath:rules/*.sql");
		Arrays.sort(rules, Comparator.comparing(Resource::getFilename));
		for (Resource rule : rules) {
			long t = System.currentTimeMillis();
			int found = jdbc.update(rule.getContentAsString(StandardCharsets.UTF_8), runId);
			System.out.printf("  %-35s %6d건 %7dms%n", rule.getFilename(), found, System.currentTimeMillis() - t);
		}

		long durationMs = System.currentTimeMillis() - started;
		jdbc.update("""
				UPDATE validation_run SET duration_ms = ?,
				  rows_scanned = (SELECT COUNT(*) FROM billing_line_item),
				  finding_count = (SELECT COUNT(*) FROM validation_finding WHERE run_id = ?)
				WHERE id = ?""", durationMs, runId, runId);
		System.out.printf("검증 완료: 실행 #%d, %dms%n", runId, durationMs);
		return runId;
	}
}
