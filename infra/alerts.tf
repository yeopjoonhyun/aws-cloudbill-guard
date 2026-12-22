# 4-4 CloudWatch 경보 (+3-4 메일 알림): 검증 실행이 실패하면 메일이 온다.
# 흐름: 앱 로그 → 로그 그룹 → "Application run failed" 줄을 세는 지표 → 1건 이상이면 경보 → SNS → 메일
# 앱은 어떤 이유로 실패하든 Spring Boot가 이 줄을 ERROR로 남기고 종료 코드 1로 끝난다 (2026-12-22 로컬에서 확인).
# apply 뒤 AWS가 보내는 "Subscription Confirmation" 메일의 링크를 눌러야 알림이 온다.

variable "alert_email" {
  description = "경보 메일을 받을 주소 (terraform.tfvars에 넣는다)"
  type        = string
}

resource "aws_cloudwatch_log_group" "app" {
  name              = "/cloudbill-guard"
  retention_in_days = 3 # 12/27~28 실습용
}

# EC2의 Docker가 로그를 이 그룹에 쓸 수 있게
resource "aws_iam_role_policy" "app_logs" {
  name = "write-app-logs"
  role = aws_iam_role.app.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["logs:CreateLogStream", "logs:PutLogEvents"]
      Resource = "${aws_cloudwatch_log_group.app.arn}:*"
    }]
  })
}

resource "aws_cloudwatch_log_metric_filter" "run_failed" {
  name           = "cloudbill-run-failed"
  log_group_name = aws_cloudwatch_log_group.app.name
  pattern        = "\"Application run failed\""
  metric_transformation {
    namespace = "CloudbillGuard"
    name      = "RunFailed"
    value     = "1"
  }
}

resource "aws_sns_topic" "alerts" {
  name = "cloudbill-alerts"
}

resource "aws_sns_topic_subscription" "email" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

resource "aws_cloudwatch_metric_alarm" "run_failed" {
  alarm_name          = "cloudbill-run-failed"
  alarm_description   = "CloudBill Guard 실행이 실패했다. 로그 그룹 /cloudbill-guard를 확인한다"
  namespace           = "CloudbillGuard"
  metric_name         = "RunFailed"
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 1
  comparison_operator = "GreaterThanOrEqualToThreshold"
  treat_missing_data  = "notBreaching" # 실행이 없는 시간은 정상으로 본다
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn] # 회복도 메일로
}
