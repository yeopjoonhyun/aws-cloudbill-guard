package com.cloudbillguard.ai;

import com.cloudbillguard.ai.ClaimVerifier.*;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LocalSummaryTest {
    private void verify(String customer, String date, double amount, String cause) throws IOException {
        var item = new AiItem("F1", customer, "AmazonEC2", date, "비용 급증이 감지되었습니다.",
                List.of(cause), List.of("서비스 사용량을 확인하세요."), List.of(new Evidence("그날 비용", amount)));
        LocalSummary.validate(List.of(LocalSummary.sample()), new AiReport(List.of(item)));
    }

    @Test void checksFactsAndHypothesis() throws IOException {
        String date = "2026-11-15", alias = "고객-1", cause = "사용량 증가 가능성";
        verify(alias, date, 42.5, cause);
        assertThrows(IOException.class, () -> verify(alias, date, 42.51, cause));
        assertThrows(IOException.class, () -> verify(alias, "2026-11-16", 42.5, cause));
        assertThrows(IOException.class, () -> verify("고객-9", date, 42.5, cause));
        assertThrows(IOException.class, () -> verify(alias, date, 42.5, "사용량 증가가 원인입니다."));
    }
}
