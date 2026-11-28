-- R3 단가 불일치: 사용 내역의 단가가 그날 유효했던 단가표 단가와 다르면 걸어낸다.
-- "그날 유효했던"이 핵심이다. 단가는 월중에 바뀔 수 있다 (effective_from ~ effective_to).
-- 금액 영향 = (청구 단가 - 단가표 단가) × 사용량. 양수 = 더 청구됨
-- 한계: 단가표에 없는 상품은 비교하지 않는다 (실제 CUR를 넣으면 단가표부터 채워야 한다)
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, identity_line_item_id, resource_id, amount_impact, detail)
SELECT ?, 'R3',
       b.line_item_usage_account_id,
       DATE(b.line_item_usage_start_date),
       b.identity_line_item_id,
       b.line_item_resource_id,
       (b.line_item_unblended_rate - p.rate) * b.line_item_usage_amount,
       CONCAT(b.line_item_usage_type, ' 청구 단가 ', b.line_item_unblended_rate, ' / 단가표 ', p.rate)
FROM billing_line_item b
JOIN price_catalog p
  ON p.product_code = b.line_item_product_code
 AND p.usage_type   = b.line_item_usage_type
 AND p.region_code  = b.product_region_code
 AND DATE(b.line_item_usage_start_date) >= p.effective_from
 AND (p.effective_to IS NULL OR DATE(b.line_item_usage_start_date) <= p.effective_to)
WHERE b.line_item_line_item_type = 'Usage'
  AND b.line_item_unblended_rate <> p.rate
