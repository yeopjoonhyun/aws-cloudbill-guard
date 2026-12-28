package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.cloudbillguard.ai.ClaimVerifier.*;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

public class LocalSummary {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final List<String> FACT = List.of("평소보다 비용이 증가했습니다.", "비용 급증이 감지되었습니다.");
    private static final List<String> CAUSE = List.of("사용량 증가 가능성", "단가 변경 가능성", "원인 미확인");
    private static final List<String> CHECK = List.of("서비스 사용량을 확인하세요.", "요금 변경 이력을 확인하세요.");
    private static final String COST = "그날 비용";
    static final int MUSE_PORT = 18085;
    static final int PARALLEL = 2; // 동시에 보낼 LLM 요청 수 (KServe 복제본 수와 맞춤)

    static void validate(List<Finding> input, AiReport report) throws IOException {
        var result = ClaimVerifier.verify(input, report);
        if (result.passedItems() != input.size() || result.items().size() != input.size())
            throw new FallbackMetrics.InvalidResponse("응답 대조 실패 " + result.items().stream()
                    .flatMap(row -> row.problems().stream()).toList()
                    + " (요청 " + input.size() + "건, 응답 " + result.items().size() + "건)");
        for (var row : result.items()) {
            var a = row.item();
            if (!FACT.contains(a.summary()) || a.causeCandidates().size() != 1
                    || !CAUSE.contains(a.causeCandidates().getFirst()) || a.checks().size() != 1
                    || !CHECK.contains(a.checks().getFirst()) || a.evidence().size() != 1
                    || !COST.equals(a.evidence().getFirst().label())
                    || row.finding().facts().get(COST).compareTo(BigDecimal.valueOf(a.evidence().getFirst().value())) != 0)
                throw new FallbackMetrics.InvalidResponse("검증 실패: 허용되지 않은 문장 또는 금액");
        }
    }

    static AiReport ask(List<Finding> input) throws IOException {
        return ask(input, 18080);
    }

    static AiReport ask(List<Finding> input, int port) throws IOException {
        return ask(input, port, Duration.ofSeconds(60));
    }

    static AiReport ask(List<Finding> input, int port, Duration timeout) throws IOException {
        return ask(input, port, timeout, false);
    }

    static AiReport askQwen(List<Finding> input) throws IOException {
        try {
            int port = Integer.parseInt(System.getenv().getOrDefault("CLOUDBILL_OLLAMA_PORT", "11434"));
            if (port < 1 || port > 65535) throw new IOException("잘못된 Ollama 포트");
            return ask(input, port, Duration.ofSeconds(90), true);
        } catch (NumberFormatException e) {
            throw new IOException("잘못된 Ollama 포트", e);
        }
    }

    private static AiReport ask(List<Finding> input, int port, Duration timeout, boolean ollama) throws IOException {
        var client = HttpClient.newHttpClient();
        var items = new ArrayList<AiItem>();
        try (var pool = Executors.newFixedThreadPool(port == MUSE_PORT || ollama ? 1 : PARALLEL)) {
            var pending = new ArrayList<Future<AiItem>>();
            for (Finding f : input) pending.add(pool.submit(() -> request(client, f, port, timeout, ollama)));
            for (var p : pending) {
                try {
                    items.add(p.get()); // 입력 순서대로 모은다
                } catch (ExecutionException e) {
                    pending.forEach(other -> other.cancel(true));
                    throw e.getCause() instanceof Exception cause ? cause : e; // 아래에서 원래 오류 종류로 구분
                }
            }
            var report = new AiReport(items);
            validate(input, report);
            return report;
        } catch (FallbackMetrics.InvalidResponse e) {
            throw e;
        } catch (java.net.ConnectException e) {
            throw new IOException("로컬 서버 연결 실패 (포트 " + port + ")", e);
        } catch (HttpTimeoutException e) {
            throw new IOException("로컬 요청 시간 초과 (" + timeout.toMillis() + " ms)", e);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new FallbackMetrics.InvalidResponse("로컬 응답 JSON 형식 오류", e);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("로컬 요약 검증 실패: " + e.getMessage(), e);
        }
    }

    private static AiItem request(HttpClient client, Finding f, int port, Duration timeout, boolean ollama) throws Exception {
        var fields = new LinkedHashMap<String,Object>();
        fields.put("customer", Map.of("enum", List.of(f.alias())));
        fields.put("date", Map.of("type","string"));
        fields.put("amount", Map.of("type","number"));
        fields.put("summary", Map.of("enum", FACT));
        fields.put("hypothesis", Map.of("enum", CAUSE));
        fields.put("check", Map.of("enum", CHECK));
        var schema = Map.of("type","object","properties",fields,"required",fields.keySet(),"additionalProperties",false);
        // Map.of 순서는 JVM마다 달라질 수 있어 추론 입력의 순서를 고정한다.
        var facts = new LinkedHashMap<String,Object>();
        facts.put("date", f.date().toString());
        facts.put("customer", f.alias());
        facts.put("amount", f.facts().get(COST));
        var prompt = "비용 급증을 한국어로 요약하세요. customer, date, amount를 그대로 복사하세요. "
                + (ollama || port == MUSE_PORT ? "비용만으로 원인을 확정할 수 없으면 원인 미확인을 선택하세요. " : "")
                + "서비스 "
                + f.service() + " 직전 평균 " + f.facts().get("직전 7일 평균") + "\n"
                + JSON.writeValueAsString(facts);
        var messages = List.of(Map.of("role","user","content",prompt));
        String content;
        if (ollama) {
            var answer = post(client, port, timeout, "/api/chat", Map.of(
                    "model", "qwen3.6:35b-a3b", "messages", messages, "stream", false,
                    "think", false, "keep_alive", "1m", "format", schema,
                    "options", Map.of("temperature", 0, "num_predict", 256, "num_ctx", 4096)));
            content = answer.at("/message/content").asText();
        } else if (port == MUSE_PORT) {
            // Muse의 답변 채널에서 바로 JSON 생성을 시작한다.
            var template = post(client, port, timeout, "/apply-template",
                    Map.of("messages", messages, "reasoning_effort", "low")).required("prompt").asText();
            content = post(client, port, timeout, "/completion", Map.of(
                    "prompt", template + " to=user<|message|>", "temperature", 0,
                    "n_predict", 256, "json_schema", schema)).required("content").asText();
        } else {
            content = post(client, port, timeout, "/v1/chat/completions", Map.of(
                    "messages", messages, "temperature", 0, "max_tokens", 256, "json_schema", schema))
                    .at("/choices/0/message/content").asText();
        }
        var a = JSON.readTree(content);
        if (!a.isObject() || a.size() != fields.size() || !a.path("amount").isNumber()
                || fields.keySet().stream().anyMatch(k -> !k.equals("amount") && !a.path(k).isTextual()))
            throw new FallbackMetrics.InvalidResponse("JSON 형식 오류");
        return new AiItem(f.ref(), a.required("customer").asText(), f.service(), a.required("date").asText(),
                a.required("summary").asText(), List.of(a.required("hypothesis").asText()),
                List.of(a.required("check").asText()), List.of(new Evidence(COST,a.get("amount").doubleValue())));
    }

    private static JsonNode post(HttpClient client, int port, Duration timeout, String path, Object body)
            throws IOException, InterruptedException {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(timeout).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
        var res = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new IOException("HTTP " + res.statusCode());
        return JSON.readTree(res.body());
    }

    static Finding sample() {
        return new Finding("F1","고객-1","fake","AmazonEC2",LocalDate.parse("2026-11-15"),
                Map.of(COST,new BigDecimal("42.50"),"직전 7일 평균",BigDecimal.TEN));
    }

    public static void main(String[] args) throws IOException {
        var f = sample();
        System.out.println(f.alias()+" "+f.service()+" "+f.date()+" USD "+f.facts());
        int port = args.length == 0 ? 18080 : switch (args[0]) {
            case "--container" -> 18082;
            case "--kserve" -> 18083;
            case "--muse" -> MUSE_PORT;
            default -> throw new IllegalArgumentException("지원 옵션: --container, --kserve, --muse");
        };
        System.out.println("로컬 추론 포트 " + port);
        System.out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(ask(List.of(f), port)));
        System.out.println("검증 통과 1/1");
    }
}
