package com.cloudbillguard.ingest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * CSV를 DB에 넣는다. 실제 CUR 파일과 가짜 CSV가 같은 loadCur를 지난다.
 * 청구 내역은 (결제 계정, 청구 기간) 단위로 지우고 다시 넣는다. AWS가 같은 달 파일을 여러 번 고쳐 보내기 때문이다.
 */
@Component
public class CsvLoader {

	private final JdbcTemplate jdbc;

	public CsvLoader(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 생성기가 만든 파일 5개를 한 번에 넣는다. 하나라도 실패하면 전부 되돌린다. */
	@Transactional
	public void loadFake(Path dir, long seed) throws IOException {
		jdbc.update("DELETE FROM price_catalog");
		insert("INSERT INTO price_catalog VALUES (?,?,?,?,?,?)", dir.resolve("fake_price_catalog.csv"), r -> new Object[] {
				r.get("product_code"), r.get("usage_type"), r.get("region_code"), new BigDecimal(r.get("rate")),
				date(r.get("effective_from")), date(r.get("effective_to"))});

		jdbc.update("DELETE FROM credit_agreement");
		insert("INSERT INTO credit_agreement (account_id, product_code, discount_rate, valid_from, valid_to) VALUES (?,?,?,?,?)",
				dir.resolve("fake_credit_agreement.csv"), r -> new Object[] {
						r.get("account_id"), blank(r.get("product_code")), new BigDecimal(r.get("discount_rate")),
						date(r.get("valid_from")), date(r.get("valid_to"))});

		// 명세서도 청구 내역처럼 같은 기간 것을 지우고 다시 넣는다. 덮어쓰기만 하면 계정 수를 줄여 다시 넣었을 때
		// 예전 계정의 명세서가 남아 R0가 "명세서는 있는데 내역이 0원"으로 걸어낸다 (계정 500개 → 5개에서 발견)
		Path invoiceFile = dir.resolve("fake_invoice_seed" + seed + ".csv");
		for (String period : readCsv(invoiceFile).stream().map(r -> r.get("bill_billing_period_start_date")).distinct().toList()) {
			jdbc.update("DELETE FROM invoice WHERE bill_billing_period_start_date = ?", date(period));
		}
		insert("INSERT INTO invoice VALUES (?,?,?,?,?)", invoiceFile, r -> new Object[] {
						r.get("bill_invoice_id"), r.get("line_item_usage_account_id"),
						date(r.get("bill_billing_period_start_date")), new BigDecimal(r.get("total_amount")), r.get("currency_code")});

		jdbc.update("DELETE FROM planted_error WHERE seed = ?", seed);
		insert("""
				INSERT INTO planted_error (seed, error_type, identity_line_item_id, account_id, resource_id, usage_date, note)
				VALUES (?,?,?,?,?,?,?)""", dir.resolve("fake_answer_key_seed" + seed + ".csv"), r -> new Object[] {
				Long.parseLong(r.get("seed")), r.get("error_type"), blank(r.get("identity_line_item_id")),
				r.get("account_id"), blank(r.get("resource_id")), date(r.get("usage_date")), blank(r.get("note"))});

		loadCur(dir.resolve("fake_cur_seed" + seed + ".csv"));
	}

	static final int BATCH = 5000;

	/**
	 * CUR 파일(.csv 또는 .csv.gz) 하나를 넣는다. 파일에 없는 열은 무시하고, 필요한 열이 없으면 멈춘다.
	 * 파일을 한 줄씩 읽어 5,000행씩 보낸다. 파일 전체를 메모리에 올리면 100만 행에서 메모리가 모자란다 (docs/decisions.md).
	 * 1번째 읽기: 지우고 다시 넣을 (결제 계정, 청구 기간)만 모은다. 2번째 읽기: 실제로 넣는다.
	 */
	@Transactional
	public long loadCur(Path file) throws IOException {
		long started = System.currentTimeMillis();
		Set<List<Object>> payerPeriods = new LinkedHashSet<>();
		eachRow(file, r -> payerPeriods.add(
				List.of(required(r, "bill_payer_account_id"), day(required(r, "bill_billing_period_start_date")))));
		for (List<Object> pp : payerPeriods) {
			jdbc.update("DELETE FROM billing_line_item WHERE bill_payer_account_id = ? AND bill_billing_period_start_date = ?",
					pp.get(0), pp.get(1));
		}
		String source = file.getFileName().toString();
		String sql = """
				INSERT INTO billing_line_item (identity_line_item_id, bill_billing_period_start_date, bill_invoice_id,
				  bill_payer_account_id, line_item_usage_account_id, line_item_line_item_type, line_item_product_code,
				  line_item_usage_type, line_item_resource_id, line_item_usage_start_date, line_item_usage_amount,
				  line_item_unblended_rate, line_item_unblended_cost, product_region_code, resource_tags, source_file)
				VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""";
		List<Object[]> batch = new ArrayList<>(BATCH);
		long[] count = {0};
		eachRow(file, r -> {
			batch.add(new Object[] {
					required(r, "identity_line_item_id"),
					day(r.get("bill_billing_period_start_date")),
					blank(r.get("bill_invoice_id")),
					r.get("bill_payer_account_id"),
					required(r, "line_item_usage_account_id"),
					required(r, "line_item_line_item_type"),
					required(r, "line_item_product_code"),
					r.getOrDefault("line_item_usage_type", ""),
					blank(r.get("line_item_resource_id")),
					Timestamp.valueOf(Instant.parse(required(r, "line_item_usage_start_date")).atOffset(ZoneOffset.UTC).toLocalDateTime()),
					decimal(r.get("line_item_usage_amount"), BigDecimal.ZERO),
					decimal(r.get("line_item_unblended_rate"), null),
					decimal(required(r, "line_item_unblended_cost"), null),
					blank(r.get("product_region_code")),
					blank(r.get("resource_tags")),
					source});
			count[0]++;
			if (batch.size() == BATCH) {
				jdbc.batchUpdate(sql, batch);
				batch.clear();
			}
		});
		if (!batch.isEmpty()) jdbc.batchUpdate(sql, batch);
		System.out.printf("적재 완료: %s, %d행, %dms%n", source, count[0], System.currentTimeMillis() - started);
		return count[0];
	}

	private void insert(String sql, Path csv, Function<Map<String, String>, Object[]> toValues) throws IOException {
		jdbc.batchUpdate(sql, readCsv(csv).stream().map(toValues).toList());
	}

	// ---------- CSV 읽기 ----------

	/** 작은 기준표용: 파일 전체를 읽어 목록으로 돌려준다. */
	static List<Map<String, String>> readCsv(Path file) throws IOException {
		List<Map<String, String>> rows = new ArrayList<>();
		eachRow(file, rows::add);
		return rows;
	}

	/** 한 줄씩 읽어 "열 이름 → 값" 묶음으로 넘긴다. 다 읽은 줄은 메모리에 남기지 않는다. */
	static void eachRow(Path file, Consumer<Map<String, String>> action) throws IOException {
		InputStream in = Files.newInputStream(file);
		if (file.toString().endsWith(".gz")) in = new GZIPInputStream(in);
		try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			List<String> header = parseLine(br.readLine());
			for (String line; (line = br.readLine()) != null; ) {
				if (line.isEmpty()) continue;
				List<String> values = parseLine(line);
				Map<String, String> row = new HashMap<>();
				for (int i = 0; i < header.size() && i < values.size(); i++) row.put(header.get(i), values.get(i));
				action.accept(row);
			}
		}
	}

	/** CSV 한 줄을 칸으로 나눈다. 따옴표로 감싼 칸 안의 쉼표는 나누지 않고, ""는 "로 되돌린다. */
	static List<String> parseLine(String line) {
		List<String> out = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
				else if (c == '"') quoted = false;
				else cur.append(c);
			} else if (c == '"') quoted = true;
			else if (c == ',') { out.add(cur.toString()); cur.setLength(0); }
			else cur.append(c);
		}
		out.add(cur.toString());
		return out;
	}

	private static String required(Map<String, String> r, String column) {
		String v = r.get(column);
		if (v == null || v.isEmpty()) throw new IllegalArgumentException("필수 열이 비어 있거나 없음: " + column);
		return v;
	}

	private static String blank(String v) {
		return v == null || v.isEmpty() ? null : v;
	}

	private static BigDecimal decimal(String v, BigDecimal ifBlank) {
		return v == null || v.isEmpty() ? ifBlank : new BigDecimal(v);
	}

	private static LocalDate date(String v) {
		return v == null || v.isEmpty() ? null : LocalDate.parse(v);
	}

	/** "2026-09-01T00:00:00Z" 같은 시각에서 UTC 날짜만 꺼낸다. */
	private static LocalDate day(String timestamp) {
		return Instant.parse(timestamp).atOffset(ZoneOffset.UTC).toLocalDate();
	}
}
