package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;

public class LocalComparison {
    private record Server(String name, int port, String file, List<Long> times) {
        void warmUp() throws Exception {
            var uri = URI.create("http://127.0.0.1:" + port + "/v1/models");
            var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
            var response = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
            var id = new ObjectMapper().readTree(response.body()).at("/data/0/id").asText();
            // 로컬 서버는 "model.gguf", KServe는 "/model.gguf"처럼 경로를 붙여 알려 주므로 파일 이름만 비교한다
            if (!file.equals(java.nio.file.Path.of(id).getFileName().toString())) throw new IOException(port + " 모델 확인 필요: " + id);
            LocalSummary.ask(List.of(LocalSummary.sample()), port);
        }

        void measure(Finding finding) {
            long start = System.nanoTime();
            try {
                var item = LocalSummary.ask(List.of(finding), port).items().getFirst();
                long ms = (System.nanoTime() - start) / 1_000_000;
                times.add(ms);
                System.out.printf("%s %s %s USD 통과 %d ms · %s · %s%n",
                        name, item.date(), item.evidence().getFirst().value(), ms,
                        item.causeCandidates().getFirst(), item.checks().getFirst());
            } catch (IOException e) {
                System.out.println(name + " " + finding.date() + " 실패 " + e.getMessage());
            }
        }
    }

    private static Finding sample(String day, String amount) {
        return new Finding("F1", "고객-1", "fake", "AmazonEC2", LocalDate.parse(day),
                Map.of("그날 비용", new BigDecimal(amount), "직전 7일 평균", BigDecimal.TEN));
    }

    public static void main(String[] args) throws Exception {
        var small = new Server("0.5B", 18080, "model.gguf", new ArrayList<>());
        var large = new Server("1.5B", 18081, "model15.gguf", new ArrayList<>());
        var cases = List.of(LocalSummary.sample(), sample("2026-11-16","79.23"),
                sample("2026-12-01","123.45"), sample("2026-12-09","51.07"),
                sample("2026-12-18","300.00"));
        for (var server : List.of(small, large)) server.warmUp();
        for (int i = 0; i < cases.size(); i++) {
            var order = i % 2 == 0 ? List.of(small, large) : List.of(large, small);
            for (var server : order) server.measure(cases.get(i));
        }
        for (var server : List.of(small, large)) {
            var times = server.times();
            System.out.printf("%s 검증 통과 %d/%d · 성공 평균 %s ms%n", server.name(), times.size(),
                    cases.size(), times.isEmpty() ? "-" : Math.round(times.stream().mapToLong(Long::longValue).average().orElseThrow()));
        }
        if (small.times().size() + large.times().size() != cases.size() * 2)
            throw new IOException("검증 실패 항목이 있습니다.");
    }
}
