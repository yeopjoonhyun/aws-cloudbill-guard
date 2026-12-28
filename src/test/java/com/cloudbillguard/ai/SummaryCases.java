package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Synthetic inputs only. No database or cloud credentials required. */
public class SummaryCases {
    static Finding sample(int id, String service, String date, String amount, String average) {
        return new Finding("F" + id, "고객-" + id, "fake", service, LocalDate.parse(date),
                Map.of("그날 비용", new BigDecimal(amount), "직전 7일 평균", new BigDecimal(average)));
    }

    static final List<Finding> CASES = List.of(
            sample(1, "AmazonEC2", "2026-12-31", "42.50", "10"),
            sample(2, "AmazonS3", "2027-01-01", "0.01", "0"),
            sample(3, "AmazonRDS", "2024-02-29", "123456.78", "999.99"),
            sample(4, "AWSLambda", "2026-02-28", "1.05", "0.01"),
            sample(10, "AmazonCloudFront", "2026-04-30", "1000.00", "40"),
            sample(11, "AmazonDynamoDB", "2026-05-01", "99.99", "9.99"),
            sample(99, "AmazonEKS", "2026-10-31", "100.01", "10.01"),
            sample(123, "AmazonCloudWatch", "2026-11-01", "9876.54", "0"));

    public static void main(String[] args) throws IOException {
        int port = args.length == 0 ? 18080 : Integer.parseInt(args[0]);
        int passed = 0;
        for (var finding : CASES) {
            try {
                LocalSummary.ask(List.of(finding), port);
                System.out.println(finding.ref() + " PASS");
                passed++;
            } catch (IOException e) {
                System.out.println(finding.ref() + " FAIL " + e.getMessage());
            }
        }
        System.out.println("검증 통과 " + passed + "/" + CASES.size());
        if (passed != CASES.size()) throw new IOException("일부 사례 검증 실패");
    }
}
