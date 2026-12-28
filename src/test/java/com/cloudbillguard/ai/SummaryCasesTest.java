package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.cloudbillguard.ai.ClaimVerifier.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SummaryCasesTest {
    static List<Finding> cases() {
        return SummaryCases.CASES;
    }

    private AiReport report(Finding f, String customer, String date, BigDecimal amount) {
        var item = new AiItem(f.ref(), customer, f.service(), date, "비용 급증이 감지되었습니다.",
                List.of("원인 미확인"), List.of("서비스 사용량을 확인하세요."),
                List.of(new Evidence("그날 비용", amount.doubleValue())));
        return new AiReport(List.of(item));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void rejectsCorruptedReports(Finding f) throws IOException {
        var input = List.of(f);
        var date = f.date().toString();
        var cost = f.facts().get("그날 비용");
        var valid = report(f, f.alias(), date, cost);
        LocalSummary.validate(input, valid);
        assertThrows(IOException.class, () -> LocalSummary.validate(input,
                report(f, f.alias(), date, cost.add(new BigDecimal("0.01")))));
        assertThrows(IOException.class, () -> LocalSummary.validate(input,
                report(f, f.alias(), f.date().plusDays(1).toString(), cost)));
        assertThrows(IOException.class, () -> LocalSummary.validate(input,
                report(f, "고객-999", date, cost)));
        assertThrows(IOException.class, () -> LocalSummary.validate(input, new AiReport(List.of())));
        var item = valid.items().getFirst();
        assertThrows(IOException.class, () -> LocalSummary.validate(input, new AiReport(List.of(item, item))));
    }
}
