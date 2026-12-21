package com.cloudbillguard.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalFailureTest {
    private HttpServer server;
    private int port;
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch received = new CountDownLatch(1);
    private static final Duration LIMIT = Duration.ofSeconds(3);

    @BeforeEach void bind() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
    }

    @AfterEach void close() {
        release.countDown();
        if (server != null) server.stop(0);
    }

    private byte[] response(String amount) throws IOException {
        String content = """
                {"customer":"고객-1","date":"2026-11-15","amount":%s,
                "summary":"비용 급증이 감지되었습니다.","hypothesis":"원인 미확인",
                "check":"서비스 사용량을 확인하세요."}
                """.formatted(amount);
        return new ObjectMapper().writeValueAsBytes(Map.of("choices",
                List.of(Map.of("message", Map.of("content", content)))));
    }

    private void serve(int status, byte[] body) {
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.countDown();
                if (body == null) {
                    try { release.await(5, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    private void blocked(Duration timeout, String reason) {
        var error = assertThrows(IOException.class,
                () -> LocalSummary.ask(List.of(LocalSummary.sample()), port, timeout));
        assertTrue(error.getMessage().contains(reason), error::getMessage);
    }

    @Test @DisplayName("서버 중단 → 연결 실패 감지")
    void offline() {
        server.start();
        server.stop(0);
        server = null;
        blocked(LIMIT, "연결 실패");
    }

    @Test @DisplayName("응답 지연 → 시간 초과 감지")
    void slow() {
        serve(200, null);
        blocked(Duration.ofMillis(500), "시간 초과");
        assertEquals(0, received.getCount());
    }

    @Test @DisplayName("HTTP 503 → 서비스 오류 차단")
    void unavailable() {
        serve(503, new byte[0]);
        blocked(LIMIT, "HTTP 503");
    }

    @Test @DisplayName("깨진 JSON → 파싱 오류 차단")
    void malformed() throws IOException {
        serve(200, response("???"));
        blocked(LIMIT, "JSON 형식 오류");
    }

    @Test @DisplayName("금액 42.50 → 420.50 변조 차단")
    void wrongAmount() throws IOException {
        serve(200, response("420.50"));
        blocked(LIMIT, "그날 비용");
    }

    @Test @DisplayName("정상 응답 → 검증 통과")
    void valid() throws IOException {
        serve(200, response("42.50"));
        assertEquals(1, LocalSummary.ask(List.of(LocalSummary.sample()), port).items().size());
    }
}
