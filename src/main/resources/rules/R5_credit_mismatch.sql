-- R5 크레딧·할인 반영 오류: 계정·월·서비스마다 "약정대로면 받아야 할 할인액"과 실제 크레딧을 비교한다.
-- 약정 할인액 = -(그 달 사용 금액 합계 × 할인율). 할인율은 그 달에 유효한 약정에서 가져온다.
-- 크레딧 행이 아예 없으면 0원을 받은 것으로 본다 (누락).
-- 금액 영향 = 실제 크레딧 - 약정 크레딧. 양수 = 할인이 덜 들어가 고객에게 더 청구됨
-- 0.005달러 미만 차이는 반올림으로 보고 넘어간다.
-- 한계: 사용 내역 없이 크레딧만 있는 경우는 보지 않는다. 실제 CUR의 AWS 프로모션 크레딧은 약정과 별개라 따로 구분해야 한다.
-- 매개변수 ?: 검증 실행 번호(run_id)
INSERT INTO validation_finding (run_id, rule_code, account_id, usage_date, amount_impact, detail)
WITH usage_cost AS (
  SELECT line_item_usage_account_id     AS account_id,
         bill_billing_period_start_date AS period,
         line_item_product_code         AS product_code,
         SUM(line_item_unblended_cost)  AS cost
  FROM billing_line_item
  WHERE line_item_line_item_type = 'Usage'
  GROUP BY account_id, period, product_code
), expected AS (
  SELECT u.account_id, u.period, u.product_code,
         -ROUND(u.cost * COALESCE(MAX(a.discount_rate), 0), 10) AS credit
  FROM usage_cost u
  LEFT JOIN credit_agreement a
    ON a.account_id = u.account_id
   AND (a.product_code IS NULL OR a.product_code = u.product_code)
   AND u.period >= a.valid_from
   AND (a.valid_to IS NULL OR u.period <= a.valid_to)
  GROUP BY u.account_id, u.period, u.product_code, u.cost
), actual AS (
  SELECT line_item_usage_account_id     AS account_id,
         bill_billing_period_start_date AS period,
         line_item_product_code         AS product_code,
         SUM(line_item_unblended_cost)  AS credit
  FROM billing_line_item
  WHERE line_item_line_item_type = 'Credit'
  GROUP BY account_id, period, product_code
)
SELECT ?, 'R5',
       e.account_id,
       e.period,
       COALESCE(a.credit, 0) - e.credit,
       CONCAT(e.product_code, ' 크레딧 ', ROUND(COALESCE(a.credit, 0), 2), ' / 약정대로면 ', ROUND(e.credit, 2))
FROM expected e
LEFT JOIN actual a USING (account_id, period, product_code)
WHERE ABS(COALESCE(a.credit, 0) - e.credit) >= 0.005
