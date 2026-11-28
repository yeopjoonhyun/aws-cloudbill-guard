-- R2 누락 일자: 리소스마다 청구된 날짜를 늘어놓고, 다음 청구일까지 하루 이상 비어 있으면 걸어낸다.
-- 리소스가 생기기 전과 삭제된 뒤는 "첫 청구일 ~ 마지막 청구일" 바깥이라 걸리지 않는다.
-- 금액 영향 = -(빈 날 직전 하루 금액 × 빈 날 수). 추정값이고, 음수 = 덜 청구됨
-- 한계: 실제 데이터에서는 서버를 하루 꺼 둔 경우도 걸린다 (오탐 후보, 사람이 확인할 항목)
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, resource_id, amount_impact, detail)
WITH daily AS (
  SELECT line_item_usage_account_id AS account_id,
         line_item_resource_id      AS resource_id,
         DATE(line_item_usage_start_date) AS day,
         SUM(line_item_unblended_cost)    AS cost
  FROM billing_line_item
  WHERE line_item_line_item_type = 'Usage'
    AND line_item_resource_id IS NOT NULL
  GROUP BY account_id, resource_id, day
), with_next AS (
  SELECT daily.*,
         LEAD(day) OVER (PARTITION BY account_id, resource_id ORDER BY day) AS next_day
  FROM daily
)
SELECT ?, 'R2',
       account_id,
       day + INTERVAL 1 DAY,
       resource_id,
       -cost * (DATEDIFF(next_day, day) - 1),
       CONCAT(DATEDIFF(next_day, day) - 1, '일 청구 없음 (', day, ' 다음날부터 ', next_day, ' 전날까지)')
FROM with_next
WHERE DATEDIFF(next_day, day) > 1
