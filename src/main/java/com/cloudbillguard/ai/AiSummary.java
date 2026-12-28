package com.cloudbillguard.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.StructuredMessage;
import com.anthropic.models.messages.StructuredMessageCreateParams;
import com.anthropic.models.messages.ThinkingConfigDisabled;
import com.cloudbillguard.ai.AnomalyContext.Context;
import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.cloudbillguard.ai.ClaimVerifier.AiItem;
import com.cloudbillguard.ai.ClaimVerifier.AiReport;
import com.cloudbillguard.ai.ClaimVerifier.ItemResult;
import com.cloudbillguard.ai.ClaimVerifier.Result;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import org.springframework.stereotype.Component;

/** 기본 경로는 Muse → Qwen3.6 → SQL. Claude는 --model claude-... 로 명시한다. */
@Component
public class AiSummary {

	public static final String DEFAULT_MODEL = "auto";
	static final long MAX_OUTPUT_TOKENS = 4000; // 한 번 호출로 나갈 수 있는 출력 요금의 상한
	static final int MAX_FINDINGS = 10;        // 데이터가 커져도 요청이 커지지 않게 금액이 큰 급증만

	static final String SYSTEM = """
			당신은 클라우드 청구 데이터를 검토하는 빌링 분석가입니다. 사용자가 보내는 비용 급증 항목마다 원인 후보와 사람이 확인할 항목을 정리합니다.
			이 응답은 프로그램이 숫자 하나하나를 데이터베이스와 대조합니다. 그래서 다음을 지켜 주세요.
			- 모든 급증 번호(F1, F2, ...)에 하나씩 답합니다.
			- 고객, 서비스, 날짜는 주어진 그대로 씁니다. 고객은 가명으로만 부릅니다.
			- 근거로 쓴 숫자는 evidence에 주어진 이름과 값 그대로 넣습니다. 새로 계산하거나 추정한 숫자는 넣지 않습니다.
			- summary, causeCandidates, checks의 문장에는 숫자를 쓰지 않습니다. 숫자는 evidence에만 둡니다.
			- 데이터로 알 수 없는 것은 단정하지 말고 확인할 항목으로 남깁니다.""";

	private final AnomalyContext context;

	public AiSummary(AnomalyContext context) {
		this.context = context;
	}

	public void run(YearMonth month, String model, boolean dryRun, Path from, Path outDir) throws IOException {
		Context ctx = context.build(month, MAX_FINDINGS);
		if (ctx.findings().isEmpty()) {
			System.out.println(month + "에는 비용 급증이 없습니다.");
			return;
		}
		boolean auto = DEFAULT_MODEL.equals(model);
		boolean local = "muse".equals(model) || "local".equals(model);
		if (dryRun) {
			if (auto || local) {
				System.out.println("요약 경로 " + (auto ? "Muse → Qwen3.6 → SQL" : model) + " (호출 없음)");
				ctx.findings().forEach(f -> System.out.println(f.alias() + " " + f.service() + " " + f.date()
						+ " 그날 비용 " + f.facts().get("그날 비용") + " 직전 평균 " + f.facts().get("직전 7일 평균")));
				return;
			}
			System.out.println("=== 시스템 지시 ===\n" + SYSTEM + "\n\n=== 보낼 내용 (API는 호출하지 않음) ===\n" + ctx.prompt());
			return;
		}
		Files.createDirectories(outDir);
		AiReport report;
		String suffix = "";
		String source = model;
		if (from != null) {
			report = load(from);
			if (local || (auto && from.getFileName().toString().endsWith("-auto.json")))
				LocalSummary.validate(ctx.findings(), report);
			if (auto) source = "저장본";
			suffix = "muse".equals(model) ? "-muse-reverified" : "-reverified"; // 원래 리포트를 덮어쓰지 않는다
			System.out.println("저장된 응답을 다시 검증합니다 (API 호출 없음): " + from);
		} else {
			if (auto) {
				var outcome = SummaryFallback.run(ctx.findings());
				report = outcome.report();
				source = outcome.source();
				suffix = "-auto";
				System.out.println("최종 요약 경로 " + source);
				save(report, outDir.resolve("ai-raw-" + month + suffix + ".json"));
			} else if (local) {
				report = "muse".equals(model) ? LocalSummary.ask(ctx.findings(), LocalSummary.MUSE_PORT) : LocalSummary.ask(ctx.findings());
				suffix = "-" + model;
				save(report, outDir.resolve("ai-raw-" + month + suffix + ".json"));
			} else {
				if (System.getenv("ANTHROPIC_API_KEY") == null) {
					throw new IllegalStateException("ANTHROPIC_API_KEY 환경변수가 없습니다. --dry-run으로 보낼 내용만 확인할 수 있습니다");
				}
				report = ask(model, ctx.prompt());
				// 원본 응답을 남겨 둔다. 검증기를 고쳐도 돈을 다시 쓰지 않고 같은 응답으로 재검증할 수 있다
				Path raw = outDir.resolve("ai-raw-" + month + ".json");
				save(report, raw);
				System.out.println("원본 응답 저장: " + raw);
			}
		}
		Result result = ClaimVerifier.verify(ctx.findings(), report);
		Path file = outDir.resolve("ai-summary-" + month + suffix + ".md");
		Files.writeString(file, markdown(month, source, result), StandardCharsets.UTF_8);
		System.out.printf("AI 요약 작성: %s (항목 통과 %d/%d, 숫자·이름 대조 %d/%d)%n",
				file, result.passedItems(), result.items().size(), result.claimsOk(), result.claims());
	}

	// SDK 내부 JSON 변환기(ObjectMappers.jsonMapper)는 record를 읽지 못해 빈 객체 "{ }"로 저장됐다. 일반 ObjectMapper를 쓴다
	private static final ObjectMapper JSON = new ObjectMapper();

	static void save(AiReport report, Path file) throws IOException {
		JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), report);
	}

	static AiReport load(Path file) throws IOException {
		AiReport report = JSON.readValue(file.toFile(), AiReport.class);
		if (report.items() == null || report.items().isEmpty()) {
			throw new IllegalStateException("저장된 응답에 항목이 없습니다: " + file);
		}
		return report;
	}

	private AiReport ask(String model, String prompt) {
		AnthropicClient client = AnthropicOkHttpClient.fromEnv();
		StructuredMessageCreateParams<AiReport> params = MessageCreateParams.builder()
				.model(model)
				.maxTokens(MAX_OUTPUT_TOKENS)
				// 생각하는 데 쓰는 토큰도 출력 요금이다. 정해진 형식을 채우는 일이라 끄고, 통과율이 떨어지면 다시 켠다
				.thinking(ThinkingConfigDisabled.builder().build())
				.system(SYSTEM)
				.addUserMessage(prompt)
				.outputConfig(AiReport.class) // 응답이 AiReport 모양을 따르게 한다 (structured outputs)
				.build();
		StructuredMessage<AiReport> message = client.messages().create(params);
		StopReason stop = message.stopReason().orElse(null);
		if (StopReason.REFUSAL.equals(stop)) throw new IllegalStateException("모델이 응답을 거절했습니다");
		if (StopReason.MAX_TOKENS.equals(stop)) throw new IllegalStateException("응답이 길이 제한에서 잘렸습니다");
		System.out.printf("토큰: 입력 %d, 출력 %d%n", message.usage().inputTokens(), message.usage().outputTokens());
		return message.content().stream()
				.flatMap(block -> block.text().stream())
				.map(text -> text.text())
				.findFirst()
				.orElseThrow(() -> new IllegalStateException("응답에 본문이 없습니다"));
	}

	static String markdown(YearMonth month, String model, Result r) {
		StringBuilder md = new StringBuilder("# ").append(month).append(" 비용 급증 AI 요약\n\n");
		md.append(switch (model) {
			case "sql" -> "Muse와 Qwen3.6 실패로 SQL 조회 결과에서 직접 생성했습니다. ";
			case "qwen3.6" -> "Muse 실패 후 Qwen3.6 35B-A3B 응답을 검증했습니다. ";
			case "저장본" -> "저장된 응답을 데이터베이스 값과 대조했습니다. ";
			default -> "모델 `" + model + "`의 응답을 데이터베이스 값과 대조했습니다. ";
		})
				.append("**항목 통과 ").append(r.passedItems()).append("/").append(r.items().size())
				.append(", 숫자·이름 대조 ").append(r.claimsOk()).append("/").append(r.claims()).append("**\n\n");
		md.append("고객 가명은 이 리포트에서만 실제 계정과 함께 보입니다. 모델 호출 시에는 가명만 사용합니다.\n");

		md.append("\n## 검증 통과\n");
		r.items().stream().filter(ItemResult::passed).forEach(i -> item(md, i));
		if (r.passedItems() == 0) md.append("\n없음\n");

		md.append("\n## 검증 실패 (위 요약에서 뺌)\n");
		r.items().stream().filter(i -> !i.passed()).forEach(i -> {
			item(md, i);
			md.append("\n틀린 곳:\n");
			i.problems().forEach(p -> md.append("- ❌ ").append(p).append('\n'));
		});
		if (r.passedItems() == r.items().size()) md.append("\n없음\n");

		if (!r.unanswered().isEmpty()) {
			md.append("\n## AI가 답하지 않은 급증\n\n");
			r.unanswered().forEach(f -> md.append("- ").append(title(f)).append('\n'));
		}
		return md.toString();
	}

	private static void item(StringBuilder md, ItemResult i) {
		AiItem a = i.item();
		md.append("\n### ").append(i.finding() == null ? a.findingRef() + " (없는 번호)" : title(i.finding())).append("\n\n");
		md.append(a.summary()).append("\n\n원인 후보:\n");
		if (a.causeCandidates() != null) a.causeCandidates().forEach(c -> md.append("- ").append(c).append('\n'));
		md.append("\n확인할 것:\n");
		if (a.checks() != null) a.checks().forEach(c -> md.append("- ").append(c).append('\n'));
		md.append("\n근거 숫자: ");
		if (a.evidence() != null) a.evidence().forEach(e -> md.append(e.label()).append(" ").append(e.value()).append(" · "));
		md.append('\n');
	}

	private static String title(Finding f) {
		return f.ref() + " · " + f.alias() + " (" + f.accountId() + ") · " + f.service() + " · " + f.date();
	}
}
