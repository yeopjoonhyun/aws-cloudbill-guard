-- R0 총액 대사: 명세서 총액과 그 명세서에 속한 청구 내역의 합계가 다르면 걸어낸다.
-- 금액 영향 = 명세서 총액 - 내역 합계 (양수면 내역보다 더 청구됨, 음수면 덜 청구됨)
-- 0.005달러 미만 차이는 센트 단위 반올림으로 보고 넘어간다 (실제 청구서는 센트까지만 적힌다)
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, amount_impact, detail)
SELECT ?, 'R0',
       i.line_item_usage_account_id,
       i.bill_billing_period_start_date,
       i.total_amount - COALESCE(SUM(b.line_item_unblended_cost), 0),
       CONCAT(i.bill_invoice_id, ' 명세서 ', ROUND(i.total_amount, 2),
              ' / 내역 합계 ', ROUND(COALESCE(SUM(b.line_item_unblended_cost), 0), 2))
FROM invoice i
LEFT JOIN billing_line_item b ON b.bill_invoice_id = i.bill_invoice_id
GROUP BY i.bill_invoice_id, i.line_item_usage_account_id, i.bill_billing_period_start_date, i.total_amount
HAVING ABS(i.total_amount - COALESCE(SUM(b.line_item_unblended_cost), 0)) >= 0.005
