-- 앱이 켜질 때마다 실행된다. IF NOT EXISTS라서 이미 있는 테이블은 건드리지 않는다.
-- 열 이름은 CUR 2.0과 같게 유지한다. 설명은 docs/fake-data-schema.md

-- 청구 내역 (CUR 2.0 열 중 규칙에 필요한 것만)
CREATE TABLE IF NOT EXISTS billing_line_item (
  id                              BIGINT AUTO_INCREMENT PRIMARY KEY,
  identity_line_item_id           VARCHAR(100)   NOT NULL,
  bill_billing_period_start_date  DATE           NOT NULL,
  bill_invoice_id                 VARCHAR(60),
  bill_payer_account_id           CHAR(12)       NOT NULL,
  line_item_usage_account_id      CHAR(12)       NOT NULL,
  line_item_line_item_type        VARCHAR(40)    NOT NULL,
  line_item_product_code          VARCHAR(60)    NOT NULL,
  line_item_usage_type            VARCHAR(120)   NOT NULL,
  line_item_resource_id           VARCHAR(255),
  line_item_usage_start_date      DATETIME       NOT NULL,
  line_item_usage_amount          DECIMAL(20,8)  NOT NULL,
  line_item_unblended_rate        DECIMAL(20,10),
  line_item_unblended_cost        DECIMAL(20,10) NOT NULL,
  product_region_code             VARCHAR(30),
  resource_tags                   JSON,
  source_file                     VARCHAR(255)   NOT NULL,
  UNIQUE KEY uk_line_item (identity_line_item_id, line_item_usage_start_date),
  KEY idx_period (bill_billing_period_start_date),
  KEY idx_account_day (line_item_usage_account_id, line_item_usage_start_date)
);

-- 단가표 (R3 단가 불일치의 기준)
CREATE TABLE IF NOT EXISTS price_catalog (
  product_code    VARCHAR(60)    NOT NULL,
  usage_type      VARCHAR(120)   NOT NULL,
  region_code     VARCHAR(30)    NOT NULL,
  rate            DECIMAL(20,10) NOT NULL,
  effective_from  DATE           NOT NULL,
  effective_to    DATE,
  PRIMARY KEY (product_code, usage_type, region_code, effective_from)
);

-- 고객별 할인 약정 (R5 크레딧·할인 반영 오류의 기준)
CREATE TABLE IF NOT EXISTS credit_agreement (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  account_id     CHAR(12)     NOT NULL,
  product_code   VARCHAR(60),
  discount_rate  DECIMAL(5,4) NOT NULL,
  valid_from     DATE         NOT NULL,
  valid_to       DATE
);

-- 고객 계정별 월 명세서 (R0 총액 대사의 기준)
CREATE TABLE IF NOT EXISTS invoice (
  bill_invoice_id                 VARCHAR(60)    PRIMARY KEY,
  line_item_usage_account_id      CHAR(12)       NOT NULL,
  bill_billing_period_start_date  DATE           NOT NULL,
  total_amount                    DECIMAL(20,10) NOT NULL,
  currency_code                   CHAR(3)        NOT NULL DEFAULT 'USD'
);

-- 정답지. 생성기가 만들고 채점할 때만 읽는다. 검증 규칙은 이 테이블을 읽으면 안 된다.
CREATE TABLE IF NOT EXISTS planted_error (
  id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
  seed                   BIGINT       NOT NULL,
  error_type             VARCHAR(30)  NOT NULL,
  identity_line_item_id  VARCHAR(100),
  account_id             CHAR(12)     NOT NULL,
  resource_id            VARCHAR(255),
  usage_date             DATE         NOT NULL,
  note                   VARCHAR(255)
);

-- 검증 실행 한 번의 기록. 처리 시간 측정의 출처
CREATE TABLE IF NOT EXISTS validation_run (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  started_at     DATETIME(3) NOT NULL,
  duration_ms    BIGINT,
  rows_scanned   BIGINT,
  finding_count  INT
);

-- 규칙이 찾아낸 문제 하나하나. amount_impact는 금액 영향(USD), 리포트는 이 값이 큰 순으로 정렬한다
CREATE TABLE IF NOT EXISTS validation_finding (
  id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
  run_id                 BIGINT        NOT NULL,
  rule_code              VARCHAR(10)   NOT NULL,
  account_id             CHAR(12)      NOT NULL,
  usage_date             DATE          NOT NULL,
  identity_line_item_id  VARCHAR(100),
  resource_id            VARCHAR(255),
  amount_impact          DECIMAL(20,10),
  detail                 VARCHAR(255),
  KEY idx_run_rule (run_id, rule_code)
);
