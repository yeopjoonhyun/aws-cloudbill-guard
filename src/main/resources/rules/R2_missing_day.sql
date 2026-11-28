-- R2 누락 일자: 리소스마다 청구 내역을 시각 순서로 늘어놓고, 다음 내역까지 하루 이상 비어 있으면 걸어낸다.
-- 리소스가 생기기 전과 삭제된 뒤는 "첫 청구 ~ 마지막 청구" 바깥이라 걸리지 않는다.
-- 같은 날 내역이 여러 개면 날짜 차이가 0이라 상관없다. 그래서 하루 단위로 먼저 묶지 않는다
-- (먼저 묶으면 107만 개 묶음을 임시 표에 담다가 메모리가 넘쳐 17초, 이 방식은 8초. docs/measurement.md)
-- 금액 영향 = -(빈 날 직전 하루 금액 × 빈 날 수). 추정값이고, 음수 = 덜 청구됨
-- 한계: 실제 데이터에서는 서버를 하루 꺼 둔 경우도 걸린다 (오탐 후보, 사람이 확인할 항목)
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, resource_id, amount_impact, detail)
WITH ordered AS (
  SELECT line_item_usage_account_id AS account_id,
         line_item_resource_id      AS resource_id,
         line_item_usage_start_date AS ts,
         LEAD(line_item_usage_start_date) OVER (PARTITION BY line_item_usage_account_id, line_item_resource_id
                                                ORDER BY line_item_usage_start_date) AS next_ts
  FROM billing_line_item
  WHERE line_item_line_item_type = 'Usage'
    AND line_item_resource_id IS NOT NULL
), gaps AS (
  SELECT account_id, resource_id, DATE(ts) AS day, DATE(next_ts) AS next_day
  FROM ordered
  WHERE DATEDIFF(next_ts, ts) > 1
)
SELECT ?, 'R2',
       g.account_id,
       g.day + INTERVAL 1 DAY,
       g.resource_id,
       -(SELECT SUM(b.line_item_unblended_cost)
           FROM billing_line_item b
          WHERE b.line_item_line_item_type = 'Usage'
            AND b.line_item_usage_account_id = g.account_id
            AND b.line_item_resource_id = g.resource_id
            AND b.line_item_usage_start_date >= g.day
            AND b.line_item_usage_start_date < g.day + INTERVAL 1 DAY) * (DATEDIFF(g.next_day, g.day) - 1),
       CONCAT(DATEDIFF(g.next_day, g.day) - 1, '일 청구 없음 (', g.day, ' 다음날부터 ', g.next_day, ' 전날까지)')
FROM gaps g
