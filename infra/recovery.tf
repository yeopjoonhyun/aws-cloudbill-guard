# 서버 자동 복구. 절차와 측정 방법은 docs/recovery/README.md
#   off   : 새 감시 없음 (지금 경보가 고장을 놓치는지 볼 때)
#   watch : 감시와 경보만 (사람이 고칠 때)
#   auto  : 경보가 울리면 복구 절차까지 실행
# 바꾸기: terraform apply -var recovery_stage=auto
variable "recovery_stage" {
  type    = string
  default = "off"
  validation {
    condition     = contains(["off", "watch", "auto"], var.recovery_stage)
    error_message = "off, watch, auto 중 하나여야 한다."
  }
}

module "recovery" {
  source = "./recovery"
  count  = var.recovery_stage == "off" ? 0 : 1

  auto             = var.recovery_stage == "auto"
  instance_id      = aws_instance.app.id
  instance_arn     = aws_instance.app.arn
  app_role_name    = aws_iam_role.app.name
  alerts_topic_arn = aws_sns_topic.alerts.arn
}
