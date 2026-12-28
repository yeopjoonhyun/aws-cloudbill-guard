package com.cloudbillguard.ai;

import com.cloudbillguard.ai.ClaimVerifier.*;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SummaryFallbackTest {
    private final List<AnomalyContext.Finding> findings = List.of(LocalSummary.sample());

    private AiReport response(double amount) {
        var f = findings.getFirst();
        return new AiReport(List.of(new AiItem(f.ref(), f.alias(), f.service(), f.date().toString(),
                "비용 급증이 감지되었습니다.", List.of("원인 미확인"), List.of("서비스 사용량을 확인하세요."),
                List.of(new Evidence("그날 비용", amount)))));
    }

    @Test void primarySuccessSkipsQwen() throws IOException {
        assertEquals("auto", AiSummary.DEFAULT_MODEL);
        var result = SummaryFallback.select(findings, f -> response(42.5), f -> fail("unexpected fallback"));
        assertEquals("muse", result.source());
    }

    @Test void wrongAmountTriggersQwen() throws IOException {
        var result = SummaryFallback.select(findings, f -> response(42.51), f -> response(42.50));
        assertEquals("qwen3.6", result.source());
        assertEquals(response(42.50), result.report());
    }

    @Test void timeoutAndPartialReportUseSqlForWholeBatch() throws IOException {
        var result = SummaryFallback.select(SummaryCases.CASES,
                f -> { throw new HttpTimeoutException("timeout"); }, f -> response(42.50));
        assertEquals("sql", result.source());
        assertEquals(8, result.report().items().size());
        LocalSummary.validate(SummaryCases.CASES, result.report());
        for (var item : result.report().items()) assertEquals(List.of("원인 미확인"), item.causeCandidates());
    }

    @Test void cancellationDoesNotStartAnotherModel() {
        try {
            assertThrows(IOException.class, () -> SummaryFallback.select(findings, f -> {
                Thread.currentThread().interrupt();
                throw new IOException("cancel");
            }, f -> fail("unexpected fallback")));
        } finally {
            Thread.interrupted();
        }
    }
}
