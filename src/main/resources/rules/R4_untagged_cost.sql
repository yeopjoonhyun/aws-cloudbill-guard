-- R4 태그 없는 리소스 비용: 프로젝트 태그(user:Project)가 없는 리소스를 리소스 × 청구 월 단위로 묶어 비용 합계를 낸다.
-- 월 단위로 나누는 이유: 월별 리포트에 "이번 달에 배분하지 못한 금액"이 나와야 한다
-- 이 돈은 어느 프로젝트·부서에 배분할지 알 수 없다. 청구 오류가 아니라 비용 배분 문제다.
-- 금액 영향 = 배분하지 못한 금액 (항상 양수)
-- 사용 내역만 본다. 크레딧 행은 원래 태그가 없어서 넣으면 전부 오탐이 된다.
-- 날짜 = 그 달에 태그 없이 처음 청구된 날
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, resource_id, amount_impact, detail)
SELECT ?, 'R4',
       line_item_usage_account_id,
       MIN(DATE(line_item_usage_start_date)),
       line_item_resource_id,
       SUM(line_item_unblended_cost),
       CONCAT('태그 없이 ', COUNT(*), '건 청구, 배분 불가 금액')
FROM billing_line_item
WHERE line_item_line_item_type = 'Usage'
  AND line_item_resource_id IS NOT NULL
  AND (resource_tags IS NULL OR JSON_EXTRACT(resource_tags, '$."user:Project"') IS NULL)
GROUP BY line_item_usage_account_id, line_item_resource_id, bill_billing_period_start_date
