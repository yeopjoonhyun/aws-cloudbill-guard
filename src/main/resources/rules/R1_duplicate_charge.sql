-- R1 중복 청구: 계정·리소스·사용 유형·시각·사용량·금액이 모두 같은 사용 내역이 두 번 이상 있으면 걸어낸다.
-- 같은 서버, 같은 날이라도 사용 유형이 다르면(서버 시간 vs 데이터 전송) 정상이다.
-- 금액 영향 = 한 건 금액 × (겹친 횟수 - 1). 양수 = 더 청구됨
-- 리소스 ID가 없는 내역은 무엇이 같은 것인지 판단할 수 없어 제외한다.
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, resource_id, amount_impact, detail)
SELECT ?, 'R1',
       line_item_usage_account_id,
       DATE(line_item_usage_start_date),
       line_item_resource_id,
       line_item_unblended_cost * (COUNT(*) - 1),
       CONCAT(line_item_usage_type, ' 같은 내역 ', COUNT(*), '번 청구')
FROM billing_line_item
WHERE line_item_line_item_type = 'Usage'
  AND line_item_resource_id IS NOT NULL
GROUP BY line_item_usage_account_id, line_item_resource_id, line_item_usage_type,
         line_item_usage_start_date, line_item_usage_amount, line_item_unblended_cost
HAVING COUNT(*) > 1
