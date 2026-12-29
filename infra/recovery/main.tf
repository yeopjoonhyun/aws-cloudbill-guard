# 흐름: CloudWatch Agent → 경보 → EventBridge → Systems Manager Automation(고치기 → 확인) → 실패하면 사람에게 알림

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

variable "auto" { type = bool }
variable "instance_id" { type = string }
variable "instance_arn" { type = string }
variable "app_role_name" { type = string }
variable "alerts_topic_arn" { type = string }

data "aws_caller_identity" "me" {}
data "aws_region" "here" {}

# Slack 전달 장치. 이 Terraform이 관리하지 않으며 destroy해도 남는다 (monitoring/aws)
data "aws_cloudformation_stack" "watch" {
  name = "cloudbill-watch"
}

locals {
  region    = data.aws_region.here.region
  account   = data.aws_caller_identity.me.account_id
  namespace = "CloudbillGuard/Host"
  document  = "cloudbill-recover"
  slack     = data.aws_cloudformation_stack.watch.outputs["Topic"]

  # 고장 종류마다 경보, 연결 규칙을 하나씩 만든다
  faults = {
    docker = {
      metric    = "procstat_lookup_pid_count"
      statistic = "Maximum"
      operator  = "LessThanThreshold"
      threshold = 1
      missing   = "breaching" # 값이 안 와도 고장으로 본다. 서버나 Agent가 멈춘 경우도 여기서 잡힌다
      text      = "Docker가 멈췄다"
    }
    disk = {
      metric    = "disk_used_percent"
      statistic = "Maximum"
      operator  = "GreaterThanOrEqualToThreshold"
      threshold = 85
      missing   = "missing"
      text      = "디스크 사용률이 85% 이상이다"
    }
  }
}

# ---------- 감시: EC2에 CloudWatch Agent 설치 ----------
resource "aws_iam_role_policy" "agent" {
  name = "put-host-metrics"
  role = var.app_role_name
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Action    = "cloudwatch:PutMetricData"
      Resource  = "*"
      Condition = { StringEquals = { "cloudwatch:namespace" = local.namespace } }
    }]
  })
}

resource "aws_ssm_association" "agent" {
  name             = "AWS-RunShellScript"
  association_name = "cloudbill-agent"
  parameters       = { commands = file("${path.module}/install-agent.sh") }
  targets {
    key    = "InstanceIds"
    values = [var.instance_id]
  }
  wait_for_success_timeout_seconds = 900
  depends_on                       = [aws_iam_role_policy.agent]
}

# ---------- 경보 ----------
resource "aws_cloudwatch_metric_alarm" "fault" {
  for_each            = local.faults
  alarm_name          = "cloudbill-${each.key}-fault"
  alarm_description   = each.value.text
  namespace           = local.namespace
  metric_name         = each.value.metric
  dimensions          = { InstanceId = var.instance_id }
  statistic           = each.value.statistic
  comparison_operator = each.value.operator
  threshold           = each.value.threshold
  period              = 60
  evaluation_periods  = 2
  treat_missing_data  = each.value.missing
  alarm_actions       = [var.alerts_topic_arn]
  ok_actions          = [var.alerts_topic_arn]
  depends_on          = [aws_ssm_association.agent]
}

# 예비 경보: 복구 절차가 시작조차 못 해도 고장이 10분 이어지면 사람을 부른다
resource "aws_cloudwatch_metric_alarm" "stuck" {
  for_each            = local.faults
  alarm_name          = "cloudbill-${each.key}-stuck"
  alarm_description   = "${each.value.text}. 10분째 복구되지 않았다. 직접 확인한다"
  namespace           = local.namespace
  metric_name         = each.value.metric
  dimensions          = { InstanceId = var.instance_id }
  statistic           = each.value.statistic
  comparison_operator = each.value.operator
  threshold           = each.value.threshold
  period              = 60
  evaluation_periods  = 10
  treat_missing_data  = each.value.missing
  alarm_actions       = [var.alerts_topic_arn]
  depends_on          = [aws_ssm_association.agent]
}

# ---------- 복구 절차 ----------
resource "aws_iam_role" "automation" {
  name = "cloudbill-recover-automation"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "ssm.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = local.account } }
    }]
  })
}

# 이 EC2 한 대에 명령 보내기 + 결과 읽기 + 알림 두 곳
resource "aws_iam_role_policy" "automation" {
  name = "recover-one-instance"
  role = aws_iam_role.automation.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = "ssm:SendCommand"
        Resource = [var.instance_arn, "arn:aws:ssm:${local.region}::document/AWS-RunShellScript"]
      },
      {
        Effect   = "Allow"
        Action   = ["ssm:ListCommands", "ssm:ListCommandInvocations", "ssm:GetCommandInvocation", "ssm:DescribeInstanceInformation"]
        Resource = "*"
      },
      { Effect = "Allow", Action = "sns:Publish", Resource = [var.alerts_topic_arn, local.slack] },
    ]
  })
}

resource "aws_ssm_document" "recover" {
  name            = local.document
  document_type   = "Automation"
  document_format = "JSON"
  content = jsonencode({
    schemaVersion = "0.3"
    description   = "CloudBill Guard 서버 복구: 고치기, 확인, 실패하면 사람에게 알림"
    assumeRole    = aws_iam_role.automation.arn
    parameters = {
      Fault = { type = "String", allowedValues = keys(local.faults) }
    }
    mainSteps = [
      {
        name           = "Repair"
        action         = "aws:runCommand"
        timeoutSeconds = 300
        onFailure      = "step:NotifyMail"
        nextStep       = "Verify"
        inputs = {
          DocumentName   = "AWS-RunShellScript"
          InstanceIds    = [var.instance_id]
          TimeoutSeconds = 60
          Parameters     = { commands = ["set -- {{ Fault }}", file("${path.module}/repair.sh")] }
        }
      },
      {
        name           = "Verify"
        action         = "aws:runCommand"
        timeoutSeconds = 300
        onFailure      = "step:NotifyMail"
        isEnd          = true
        inputs = {
          DocumentName   = "AWS-RunShellScript"
          InstanceIds    = [var.instance_id]
          TimeoutSeconds = 60
          Parameters     = { commands = ["set -- {{ Fault }}", file("${path.module}/check.sh")] }
        }
      },
      {
        name      = "NotifyMail"
        action    = "aws:executeAwsApi"
        onFailure = "Continue" # 메일이 실패해도 Slack은 보낸다
        nextStep  = "NotifySlack"
        inputs = {
          Service  = "sns"
          Api      = "Publish"
          TopicArn = var.alerts_topic_arn
          Subject  = "CloudBill Guard: auto recovery FAILED" # SNS 메일 제목은 영문만 된다
          Message  = "자동 복구 실패: {{ Fault }}. 서버 ${var.instance_id}를 직접 확인한다. 실행 번호 {{ automation:EXECUTION_ID }}"
        }
      },
      {
        name   = "NotifySlack"
        action = "aws:executeAwsApi"
        isEnd  = true
        inputs = {
          Service  = "sns"
          Api      = "Publish"
          TopicArn = local.slack
          Message  = jsonencode({ AlarmName = "cloudbill-recovery-failed", NewStateValue = "ALARM" })
        }
      },
    ]
  })
}

# ---------- 연결: 경보가 ALARM으로 바뀌면 복구 절차 1회 실행 ----------
resource "aws_iam_role" "events" {
  name = "cloudbill-recover-events"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "events.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = local.account } }
    }]
  })
}

resource "aws_iam_role_policy" "events" {
  name = "start-recovery"
  role = aws_iam_role.events.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect = "Allow"
        Action = "ssm:StartAutomationExecution"
        Resource = [
          "arn:aws:ssm:${local.region}:${local.account}:automation-definition/${local.document}:*",
          "arn:aws:ssm:${local.region}:${local.account}:document/${local.document}",
          "arn:aws:ssm:${local.region}:${local.account}:automation-execution/*",
        ]
      },
      {
        Effect    = "Allow"
        Action    = "iam:PassRole"
        Resource  = aws_iam_role.automation.arn
        Condition = { StringEquals = { "iam:PassedToService" = "ssm.amazonaws.com" } }
      },
    ]
  })
}

resource "aws_cloudwatch_event_rule" "fault" {
  for_each = local.faults
  name     = "cloudbill-recover-${each.key}"
  state    = var.auto ? "ENABLED" : "DISABLED"
  event_pattern = jsonencode({
    source        = ["aws.cloudwatch"]
    "detail-type" = ["CloudWatch Alarm State Change"]
    detail = {
      alarmName = [aws_cloudwatch_metric_alarm.fault[each.key].alarm_name]
      state     = { value = ["ALARM"] }
    }
  })
}

resource "aws_cloudwatch_event_target" "recover" {
  for_each = local.faults
  rule     = aws_cloudwatch_event_rule.fault[each.key].name
  arn      = "arn:aws:ssm:${local.region}:${local.account}:automation-definition/${aws_ssm_document.recover.name}:$DEFAULT"
  role_arn = aws_iam_role.events.arn
  input    = jsonencode({ Fault = [each.key] })
  retry_policy { # 한참 지난 고장에 뒤늦게 실행되지 않게
    maximum_event_age_in_seconds = 300
    maximum_retry_attempts       = 2
  }
}
