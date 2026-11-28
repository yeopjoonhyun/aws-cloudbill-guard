package com.cloudbillguard.fakedata;

import java.io.IOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Predicate;

/**
 * CUR 2.0 모양의 가짜 청구 데이터와 정답지를 만든다. 같은 시드면 항상 같은 파일이 나온다.
 * 설계: docs/fake-data-schema.md
 * 실행: ./gradlew fakeData --args="--seed 42"
 */
public final class FakeDataGenerator {

	static final String PAYER = "999900000000";
	public static final String DEFAULT_ERRORS =
			"DUPLICATE=20,MISSING_DAY=10,RATE_MISMATCH=15,UNTAGGED=5,CREDIT_ERROR=4,SPIKE=3,INVOICE_MISMATCH=3";

	/** 판매 단위 하나. base는 리소스마다 정해지는 하루 기본 사용량 범위, noise는 날마다 흔들리는 폭. */
	record Sku(String productCode, String usageType, String region, String rate,
			double minBase, double maxBase, double noise) {}

	static final Sku EC2_SMALL = new Sku("AmazonEC2", "APN2-BoxUsage:t3.micro", "ap-northeast-2", "0.0130", 24, 24, 0);
	static final Sku EC2_LARGE = new Sku("AmazonEC2", "APN2-BoxUsage:m5.large", "ap-northeast-2", "0.1180", 24, 24, 0);
	static final Sku EC2_TRANSFER = new Sku("AmazonEC2", "APN2-DataTransfer-Out-Bytes", "ap-northeast-2", "0.1260", 1, 20, 0.5);
	static final Sku RDS = new Sku("AmazonRDS", "APN2-InstanceUsage:db.t3.micro", "ap-northeast-2", "0.0260", 24, 24, 0);
	static final Sku S3 = new Sku("AmazonS3", "APN2-TimedStorage-ByteHrs", "ap-northeast-2", "0.0250", 50.0 / 30, 500.0 / 30, 0.02);
	static final Sku LAMBDA = new Sku("AWSLambda", "APN2-Lambda-GB-Second", "ap-northeast-2", "0.0000166667", 5_000, 300_000, 0.8);
	static final Sku CLOUDFRONT = new Sku("AmazonCloudFront", "AP-DataTransfer-Out-Bytes", "global", "0.1400", 5, 100, 0.5);
	static final List<Sku> RESOURCE_SKUS = List.of(EC2_SMALL, EC2_LARGE, RDS, S3, LAMBDA, CLOUDFRONT);
	// 헷갈리지만 정상인 경우: m5.large 단가가 두 번째 달 15일부터 내려간다 (단가표에도 반영됨)
	static final String EC2_LARGE_NEW_RATE = "0.1100";

	record Resource(String account, String id, Sku sku, LocalDate from, LocalDate to, double base) {}

	static final class Row {
		String id, account, type, productCode, usageType, resourceId = "", region = "", tags = "", invoiceId = "";
		LocalDate day;
		BigDecimal usage = BigDecimal.ZERO, rate, cost;
		Resource resource;

		Row copy() {
			Row r = new Row();
			r.id = id; r.account = account; r.type = type; r.productCode = productCode; r.usageType = usageType;
			r.resourceId = resourceId; r.region = region; r.tags = tags; r.invoiceId = invoiceId;
			r.day = day; r.usage = usage; r.rate = rate; r.cost = cost; r.resource = resource;
			return r;
		}
	}

	record Invoice(String id, String account, LocalDate period, BigDecimal total) {}

	private final long seed;
	private final Random rnd;
	private final LocalDate first, last, priceChangeDay;
	private final List<String> accounts = new ArrayList<>();
	private final Map<String, String> discountRates = new LinkedHashMap<>();
	private final List<Resource> resources = new ArrayList<>();
	private final List<Row> rows = new ArrayList<>();
	private final List<Invoice> invoices = new ArrayList<>();
	private final List<String[]> answers = new ArrayList<>();
	// 오류끼리 겹치지 않게, 이미 오류를 심은 "리소스|날짜"와 리소스를 기억한다
	private final Set<String> touched = new HashSet<>();
	private final Set<String> touchedResources = new HashSet<>();

	private FakeDataGenerator(long seed, int accountCount, YearMonth start, int months) {
		this.seed = seed;
		this.rnd = new Random(seed);
		this.first = start.atDay(1);
		this.last = start.plusMonths(months - 1).atEndOfMonth();
		this.priceChangeDay = start.plusMonths(1).atDay(15);
		String[] rates = {"0.0500", "0.1000", "0.0300"}; // 앞쪽 계정 3개만 할인 약정이 있다
		for (int i = 1; i <= accountCount; i++) {
			String account = String.format("1%011d", i); // AWS 계정 ID는 항상 12자리
			accounts.add(account);
			if (i <= rates.length) discountRates.put(account, rates[i - 1]);
		}
	}

	public static void main(String[] args) throws IOException {
		Map<String, String> opt = new HashMap<>();
		for (int i = 0; i + 1 < args.length; i += 2) opt.put(args[i].replaceFirst("^--", ""), args[i + 1]);
		generate(Long.parseLong(opt.getOrDefault("seed", "42")),
				Integer.parseInt(opt.getOrDefault("accounts", "5")),
				YearMonth.parse(opt.getOrDefault("start", "2026-09")),
				Integer.parseInt(opt.getOrDefault("months", "3")),
				parseErrors(opt.getOrDefault("errors", DEFAULT_ERRORS)),
				Path.of(opt.getOrDefault("out", "data")));
	}

	public static Map<String, Integer> parseErrors(String spec) {
		Map<String, Integer> m = new HashMap<>();
		for (String part : spec.split(",")) {
			String[] kv = part.split("=");
			m.put(kv[0].trim(), Integer.parseInt(kv[1].trim()));
		}
		return m;
	}

	public static void generate(long seed, int accountCount, YearMonth start, int months,
			Map<String, Integer> errors, Path outDir) throws IOException {
		if (months < 2) throw new IllegalArgumentException("months는 2 이상 (급증 탐지에 전월 데이터가 필요)");
		FakeDataGenerator g = new FakeDataGenerator(seed, accountCount, start, months);
		g.createResources();
		g.createUsageRows();
		// 순서가 중요하다: 사용 내역 오류 → 크레딧 계산 → 크레딧 오류 → 명세서 계산 → 명세서 오류
		g.plantSpikes(errors.getOrDefault("SPIKE", 0));
		g.plantDuplicates(errors.getOrDefault("DUPLICATE", 0));
		g.plantMissingDays(errors.getOrDefault("MISSING_DAY", 0));
		g.plantRateMismatches(errors.getOrDefault("RATE_MISMATCH", 0));
		g.plantUntagged(errors.getOrDefault("UNTAGGED", 0));
		g.createCredits();
		g.plantCreditErrors(errors.getOrDefault("CREDIT_ERROR", 0));
		g.createInvoices();
		g.plantInvoiceMismatches(errors.getOrDefault("INVOICE_MISMATCH", 0));
		g.write(outDir);
	}

	// ---------- 정상 데이터 ----------

	private void createResources() {
		int totalDays = (int) ChronoUnit.DAYS.between(first, last) + 1;
		for (String account : accounts) {
			int count = 10 + rnd.nextInt(21);
			for (int n = 1; n <= count; n++) {
				Sku sku = RESOURCE_SKUS.get(rnd.nextInt(RESOURCE_SKUS.size()));
				LocalDate from = first, to = last;
				int lifecycle = rnd.nextInt(10); // 10%는 중간에 생기고, 10%는 중간에 사라진다 (누락이 아님)
				if (lifecycle == 0) from = first.plusDays(10 + rnd.nextInt(totalDays - 20));
				if (lifecycle == 1) to = first.plusDays(10 + rnd.nextInt(totalDays - 20));
				double base = sku.minBase() + rnd.nextDouble() * (sku.maxBase() - sku.minBase());
				resources.add(new Resource(account, resourceId(account, sku, n), sku, from, to, base));
			}
		}
	}

	private String resourceId(String account, Sku sku, int n) {
		return switch (sku.productCode()) {
			case "AmazonEC2" -> String.format("i-%017x", rnd.nextLong() & 0xFFFFFFFFFFFFFL);
			case "AmazonRDS" -> "arn:aws:rds:ap-northeast-2:" + account + ":db:db-" + n;
			case "AmazonS3" -> "bucket-" + account + "-" + n;
			case "AWSLambda" -> "arn:aws:lambda:ap-northeast-2:" + account + ":function:fn-" + n;
			default -> "arn:aws:cloudfront::" + account + ":distribution/E" + n;
		};
	}

	private void createUsageRows() {
		Map<Resource, String> tags = new HashMap<>();
		for (Resource r : resources) {
			tags.put(r, String.format("{\"user:Project\":\"proj-%c\",\"user:Owner\":\"team-%d\"}",
					(char) ('a' + rnd.nextInt(3)), 1 + rnd.nextInt(4)));
		}
		for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
			for (Resource r : resources) {
				if (day.isBefore(r.from()) || day.isAfter(r.to())) continue;
				double daily = r.base() * (1 + (rnd.nextDouble() * 2 - 1) * r.sku().noise());
				rows.add(usageRow(r, r.sku(), day, daily, tags.get(r)));
				if (r.sku() == EC2_SMALL || r.sku() == EC2_LARGE) { // 같은 서버, 같은 날, 다른 사용 유형 (중복이 아님)
					double transfer = EC2_TRANSFER.minBase() + rnd.nextDouble() * (EC2_TRANSFER.maxBase() - EC2_TRANSFER.minBase());
					rows.add(usageRow(r, EC2_TRANSFER, day, transfer, tags.get(r)));
				}
			}
		}
	}

	private Row usageRow(Resource res, Sku sku, LocalDate day, double usage, String tags) {
		Row r = new Row();
		r.id = newId();
		r.account = res.account();
		r.type = "Usage";
		r.productCode = sku.productCode();
		r.usageType = sku.usageType();
		r.resourceId = res.id();
		r.region = sku.region();
		r.tags = tags;
		r.day = day;
		r.usage = BigDecimal.valueOf(usage).setScale(8, RoundingMode.HALF_UP);
		r.rate = new BigDecimal(sku == EC2_LARGE && !day.isBefore(priceChangeDay) ? EC2_LARGE_NEW_RATE : sku.rate());
		r.cost = cost(r.usage, r.rate);
		r.resource = res;
		return r;
	}

	private static BigDecimal cost(BigDecimal usage, BigDecimal rate) {
		return usage.multiply(rate).setScale(10, RoundingMode.HALF_UP);
	}

	private String newId() {
		return new UUID(rnd.nextLong(), rnd.nextLong()).toString();
	}

	// ---------- 오류 심기 (모두 정답지에 기록) ----------

	private void plantSpikes(int count) {
		long totalDays = ChronoUnit.DAYS.between(first, last) + 1;
		for (int k = 0; k < count; k++) {
			for (int tries = 0; ; tries++) {
				if (tries > 1000) throw new IllegalStateException("SPIKE를 심을 자리가 부족합니다");
				Resource pick = resources.get(rnd.nextInt(resources.size()));
				LocalDate start = first.plusDays(35 + rnd.nextInt((int) totalDays - 38)); // 앞 35일은 비교 기준으로 남긴다
				LocalDate end = start.plusDays(2);
				List<Row> window = rows.stream().filter(r -> r.type.equals("Usage")
						&& r.account.equals(pick.account()) && r.productCode.equals(pick.sku().productCode())
						&& !r.day.isBefore(start) && !r.day.isAfter(end)).toList();
				if (window.isEmpty() || window.stream().anyMatch(r -> touched.contains(key(r)))) continue;
				int multiplier = 3 + rnd.nextInt(8);
				for (Row r : window) {
					r.usage = r.usage.multiply(BigDecimal.valueOf(multiplier));
					r.cost = cost(r.usage, r.rate);
					touch(r);
				}
				answer("SPIKE", null, pick.account(), null, start,
						pick.sku().productCode() + " 3일간 x" + multiplier);
				break;
			}
		}
	}

	private void plantDuplicates(int count) {
		for (int k = 0; k < count; k++) {
			Row original = pickUsageRow(r -> true);
			Row dup = original.copy();
			dup.id = newId(); // 같은 사용 내역이 다른 행 번호로 한 번 더 청구된 상황
			rows.add(dup);
			touch(original);
			answer("DUPLICATE", dup.id, dup.account, dup.resourceId, dup.day, dup.usageType);
		}
	}

	private void plantMissingDays(int count) {
		for (int k = 0; k < count; k++) {
			// 리소스가 살아 있는 기간의 첫날·마지막 날은 피한다 (생성·삭제와 구분되게)
			Row r = pickUsageRow(x -> x.day.isAfter(x.resource.from()) && x.day.isBefore(x.resource.to()));
			rows.removeIf(x -> x.resourceId.equals(r.resourceId) && x.day.equals(r.day));
			touch(r);
			answer("MISSING_DAY", null, r.account, r.resourceId, r.day, null);
		}
	}

	private void plantRateMismatches(int count) {
		for (int k = 0; k < count; k++) {
			Row r = pickUsageRow(x -> true);
			BigDecimal factor = new BigDecimal("1.1").add(BigDecimal.valueOf(rnd.nextInt(5), 1)); // 1.1~1.5배
			r.rate = r.rate.multiply(factor).setScale(10, RoundingMode.HALF_UP);
			r.cost = cost(r.usage, r.rate);
			touch(r);
			answer("RATE_MISMATCH", r.id, r.account, r.resourceId, r.day, "x" + factor);
		}
	}

	private void plantUntagged(int count) {
		List<Resource> candidates = new ArrayList<>(resources.stream()
				.filter(r -> !touchedResources.contains(r.id())).toList());
		if (candidates.size() < count) throw new IllegalStateException("UNTAGGED를 심을 리소스가 부족합니다");
		Collections.shuffle(candidates, rnd);
		for (Resource res : candidates.subList(0, count)) {
			rows.stream().filter(r -> res.id().equals(r.resourceId)).forEach(r -> r.tags = "");
			touchedResources.add(res.id());
			answer("UNTAGGED", null, res.account(), res.id(), res.from(), "리소스 전체");
		}
	}

	private Row pickUsageRow(Predicate<Row> extra) {
		for (int tries = 0; tries < 100_000; tries++) {
			Row r = rows.get(rnd.nextInt(rows.size()));
			if (r.type.equals("Usage") && !touched.contains(key(r)) && extra.test(r)) return r;
		}
		throw new IllegalStateException("오류를 심을 행이 부족합니다");
	}

	private static String key(Row r) {
		return r.resourceId + "|" + r.day;
	}

	private void touch(Row r) {
		touched.add(key(r));
		touchedResources.add(r.resourceId);
	}

	// ---------- 크레딧과 명세서 ----------

	/** 할인 약정이 있는 계정에 계정·월·서비스별로 "-(사용 금액 합계 × 할인율)" 크레딧 행을 만든다. */
	private void createCredits() {
		Map<String, BigDecimal> sums = new LinkedHashMap<>();
		for (Row r : rows) {
			if (r.type.equals("Usage") && discountRates.containsKey(r.account)) {
				sums.merge(r.account + "|" + YearMonth.from(r.day) + "|" + r.productCode, r.cost, BigDecimal::add);
			}
		}
		for (var e : sums.entrySet()) {
			String[] k = e.getKey().split("\\|");
			Row c = new Row();
			c.id = newId();
			c.account = k[0];
			c.type = "Credit";
			c.productCode = k[2];
			c.usageType = "";
			c.day = YearMonth.parse(k[1]).atDay(1);
			c.cost = e.getValue().multiply(new BigDecimal(discountRates.get(k[0])))
					.setScale(10, RoundingMode.HALF_UP).negate();
			rows.add(c);
		}
	}

	private void plantCreditErrors(int count) {
		List<Row> credits = new ArrayList<>(rows.stream().filter(r -> r.type.equals("Credit")).toList());
		if (credits.size() < count) throw new IllegalStateException("CREDIT_ERROR를 심을 크레딧 행이 부족합니다");
		Collections.shuffle(credits, rnd);
		for (Row c : credits.subList(0, count)) {
			if (rnd.nextBoolean()) {
				rows.remove(c);
				answer("CREDIT_ERROR", null, c.account, null, c.day, c.productCode + " 크레딧 누락");
			} else {
				c.cost = c.cost.divide(BigDecimal.valueOf(2), 10, RoundingMode.HALF_UP);
				answer("CREDIT_ERROR", c.id, c.account, null, c.day, c.productCode + " 할인액 절반");
			}
		}
	}

	/** 고객 계정별 월 명세서. 총액 = 그 달 모든 행(사용 + 크레딧)의 합계. */
	private void createInvoices() {
		Map<String, BigDecimal> totals = new LinkedHashMap<>();
		rows.sort(Comparator.comparing((Row r) -> r.day).thenComparing(r -> r.account)); // 안정 정렬이라 결과가 재현된다
		for (Row r : rows) {
			r.invoiceId = "INV-" + YearMonth.from(r.day) + "-" + r.account;
			totals.merge(r.invoiceId, r.cost, BigDecimal::add);
		}
		for (var e : totals.entrySet()) {
			String[] p = e.getKey().split("-"); // INV-2026-09-100000000001
			invoices.add(new Invoice(e.getKey(), p[3], YearMonth.of(Integer.parseInt(p[1]), Integer.parseInt(p[2])).atDay(1), e.getValue()));
		}
	}

	private void plantInvoiceMismatches(int count) {
		if (invoices.size() < count) throw new IllegalStateException("INVOICE_MISMATCH를 심을 명세서가 부족합니다");
		List<Integer> idx = new ArrayList<>();
		for (int i = 0; i < invoices.size(); i++) idx.add(i);
		Collections.shuffle(idx, rnd);
		for (int i : idx.subList(0, count)) {
			Invoice inv = invoices.get(i);
			BigDecimal delta = BigDecimal.valueOf(1 + rnd.nextInt(5000), 2); // 0.01~50.00
			if (rnd.nextBoolean()) delta = delta.negate();
			invoices.set(i, new Invoice(inv.id(), inv.account(), inv.period(), inv.total().add(delta)));
			answer("INVOICE_MISMATCH", null, inv.account(), null, inv.period(), inv.id() + " 차액 " + delta);
		}
	}

	private void answer(String type, String lineItemId, String account, String resourceId, LocalDate day, String note) {
		answers.add(new String[] {String.valueOf(seed), type, nz(lineItemId), account, nz(resourceId), day.toString(), nz(note)});
	}

	// ---------- 파일 쓰기 ----------

	private void write(Path dir) throws IOException {
		Files.createDirectories(dir);
		writeCsv(dir.resolve("fake_cur_seed" + seed + ".csv"), List.of(
				"identity_line_item_id", "bill_billing_period_start_date", "bill_invoice_id", "bill_payer_account_id",
				"line_item_usage_account_id", "line_item_line_item_type", "line_item_product_code",
				"line_item_usage_type", "line_item_resource_id", "line_item_usage_start_date",
				"line_item_usage_amount", "line_item_unblended_rate", "line_item_unblended_cost",
				"product_region_code", "resource_tags"),
				rows.stream().map(r -> new String[] {r.id, timestamp(YearMonth.from(r.day).atDay(1)), r.invoiceId, PAYER,
						r.account, r.type, r.productCode, r.usageType, r.resourceId, timestamp(r.day),
						r.usage.toPlainString(), r.rate == null ? "" : r.rate.toPlainString(), r.cost.toPlainString(),
						r.region, r.tags}).toList());
		writeCsv(dir.resolve("fake_answer_key_seed" + seed + ".csv"), List.of(
				"seed", "error_type", "identity_line_item_id", "account_id", "resource_id", "usage_date", "note"), answers);
		writeCsv(dir.resolve("fake_invoice_seed" + seed + ".csv"), List.of(
				"bill_invoice_id", "line_item_usage_account_id", "bill_billing_period_start_date", "total_amount", "currency_code"),
				invoices.stream().map(i -> new String[] {i.id(), i.account(), i.period().toString(), i.total().toPlainString(), "USD"}).toList());
		writeCsv(dir.resolve("fake_credit_agreement.csv"), List.of(
				"account_id", "product_code", "discount_rate", "valid_from", "valid_to"),
				discountRates.entrySet().stream().map(e -> new String[] {e.getKey(), "", e.getValue(), first.toString(), ""}).toList());
		List<String[]> prices = new ArrayList<>();
		for (Sku s : List.of(EC2_SMALL, EC2_LARGE, EC2_TRANSFER, RDS, S3, LAMBDA, CLOUDFRONT)) {
			boolean changes = s == EC2_LARGE && !priceChangeDay.isAfter(last);
			prices.add(new String[] {s.productCode(), s.usageType(), s.region(), s.rate(), first.toString(),
					changes ? priceChangeDay.minusDays(1).toString() : ""});
			if (changes) prices.add(new String[] {s.productCode(), s.usageType(), s.region(), EC2_LARGE_NEW_RATE, priceChangeDay.toString(), ""});
		}
		writeCsv(dir.resolve("fake_price_catalog.csv"), List.of(
				"product_code", "usage_type", "region_code", "rate", "effective_from", "effective_to"), prices);
	}

	private static String timestamp(LocalDate d) {
		return d + "T00:00:00Z";
	}

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static void writeCsv(Path file, List<String> header, List<String[]> lines) throws IOException {
		try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
			w.write(String.join(",", header) + "\n");
			for (String[] line : lines) {
				StringJoiner j = new StringJoiner(",");
				for (String v : line) j.add(csv(v));
				w.write(j + "\n");
			}
		}
	}

	/** 쉼표·따옴표가 든 값(태그 JSON)은 따옴표로 감싸고, 안의 따옴표는 두 번 쓴다. CSV 표준 규칙. */
	private static String csv(String v) {
		return v.contains(",") || v.contains("\"") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
	}
}
