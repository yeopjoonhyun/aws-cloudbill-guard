-- A1 비용 급증: 계정·서비스별 하루 비용을 직전 7일 평균과 비교한다. 아래 둘 중 하나면 급증이다.
--   (1) 평균의 3배 이상, 그리고 0.5달러 이상 증가   (작은 서비스가 몇 센트 오른 것은 무시)
--   (2) 평균의 2배 이상, 그리고 20달러 이상 증가    (금액이 크면 배수가 작아도 잡는다)
-- 기준값은 실험으로 정했다: 시드 1~40으로 고르고, 쓰지 않은 시드 41~60에서 탐지 59/60, 오탐 16건 (docs/decisions.md)
-- 급증이 며칠 이어지면 첫날 하나만 남긴다. 직전 7일 기록이 없는 초반 7일은 비교하지 않는다.
-- 금액 영향 = 그날 비용 - 직전 7일 평균
-- 설명에 리소스 수 변화를 적는다. 늘었으면 "새 리소스 추가", 그대로면 "기존 리소스 사용량 증가"가 원인 후보다.
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, amount_impact, detail)
WITH daily AS (
  SELECT line_item_usage_account_id       AS account_id,
         line_item_product_code           AS product_code,
         DATE(line_item_usage_start_date) AS day,
         SUM(line_item_unblended_cost)    AS cost,
         COUNT(DISTINCT line_item_resource_id) AS resources
  FROM billing_line_item
  WHERE line_item_line_item_type = 'Usage'
  GROUP BY account_id, product_code, day
), scored AS (
  SELECT daily.*,
         AVG(cost) OVER prev7 AS avg7,
         COUNT(*)  OVER prev7 AS days7,
         MAX(resources) OVER prev7 AS resources7
  FROM daily
  WINDOW prev7 AS (PARTITION BY account_id, product_code ORDER BY day ROWS BETWEEN 7 PRECEDING AND 1 PRECEDING)
), flagged AS (
  SELECT scored.*,
         days7 = 7 AND ((cost >= 3 * avg7 AND cost - avg7 >= 0.5)
                     OR (cost >= 2 * avg7 AND cost - avg7 >= 20)) AS spike
  FROM scored
), with_prev AS (
  SELECT flagged.*, LAG(spike) OVER (PARTITION BY account_id, product_code ORDER BY day) AS prev_spike
  FROM flagged
)
SELECT ?, 'A1',
       account_id,
       day,
       cost - avg7,
       CONCAT(product_code, ' 하루 ', ROUND(cost, 2), ' / 직전 7일 평균 ', ROUND(avg7, 2),
              ' (', ROUND(cost / avg7, 1), '배), 리소스 ', resources7, '→', resources, '개')
FROM with_prev
WHERE spike AND NOT COALESCE(prev_spike, FALSE)
