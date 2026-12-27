# 4-3 AWS 배포 자원: EC2 t4g.small(배치 실행) + RDS db.t4g.micro(MySQL). 시드니 리전.
#   echo 'alert_email = "받을 메일 주소"' > terraform.tfvars   # 경보 메일 주소. 공개 저장소라 이 파일은 커밋하지 않는다 (.gitignore)
#   cd infra && terraform init && terraform plan     # 무엇이 생길지 미리 보기 (비용 0)
#   terraform apply                                  # 실제 생성 (12/27)
#   gh variable set AWS_DEPLOY_ROLE_ARN --body "$(terraform output -raw deploy_role_arn)"   # CI 배포 켜기
#   gh variable set AWS_INSTANCE_ID --body "$(terraform output -raw instance_id)"
#   terraform destroy                                # 전부 삭제 (12/28). 그 전에 gh variable delete로 두 변수를 지운다
# 비용을 줄이려고 기본 VPC를 쓰고 NAT는 만들지 않는다. EC2는 퍼블릭 서브넷에 두되 들어오는 포트는 하나도 열지 않는다.
# 접속은 SSH 키 대신 SSM Session Manager: aws ssm start-session --target <instance_id>
# DB 비밀번호는 RDS가 만들어 Secrets Manager에 넣는다. 저장소에도 Terraform 상태 파일에도 남지 않는다.

terraform {
  required_version = ">= 1.6"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region = "ap-southeast-2"
  default_tags {
    tags = { Project = "cloudbill-guard" } # 삭제 후 남은 자원을 이 태그로 찾는다
  }
}

data "aws_vpc" "default" {
  default = true
}

data "aws_subnets" "default" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default.id]
  }
}

# ---------- 보안 그룹: EC2는 들어오는 것 없음, RDS는 EC2에서 오는 3306만 ----------
resource "aws_security_group" "app" {
  name        = "cloudbill-app"
  description = "CloudBill Guard batch EC2, no inbound"
  vpc_id      = data.aws_vpc.default.id

  egress {
    description = "SSM, Docker image, Claude API"
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "db" {
  name        = "cloudbill-db"
  description = "MySQL from CloudBill Guard EC2 only"
  vpc_id      = data.aws_vpc.default.id

  ingress {
    description     = "MySQL from app"
    from_port       = 3306
    to_port         = 3306
    protocol        = "tcp"
    security_groups = [aws_security_group.app.id]
  }
}

# ---------- RDS MySQL ----------
resource "aws_db_subnet_group" "db" {
  name       = "cloudbill-db"
  subnet_ids = data.aws_subnets.default.ids
}

resource "aws_db_instance" "db" {
  identifier                  = "cloudbill-db"
  engine                      = "mysql"
  engine_version              = "8.4"
  instance_class              = "db.t4g.micro"
  allocated_storage           = 20
  storage_type                = "gp3"
  storage_encrypted           = true
  db_name                     = "cloudbill"
  username                    = "cloudbill"
  manage_master_user_password = true # 비밀번호를 RDS가 만들고 Secrets Manager에 보관
  db_subnet_group_name        = aws_db_subnet_group.db.name
  vpc_security_group_ids      = [aws_security_group.db.id]
  publicly_accessible         = false
  multi_az                    = false
  backup_retention_period     = 0    # 2일 실습용: 자동 백업 끔
  skip_final_snapshot         = true # destroy 때 스냅숏을 남기지 않는다 (남으면 계속 과금)
  deletion_protection         = false
  apply_immediately           = true
}

# ---------- EC2: IAM 역할 (SSM 접속 + DB 비밀번호 읽기) ----------
resource "aws_iam_role" "app" {
  name = "cloudbill-app"
  assume_role_policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Principal = { Service = "ec2.amazonaws.com" }, Action = "sts:AssumeRole" }]
  })
}

resource "aws_iam_role_policy_attachment" "ssm" {
  role       = aws_iam_role.app.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_role_policy" "db_secret" {
  name = "read-db-secret"
  role = aws_iam_role.app.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = "secretsmanager:GetSecretValue"
      Resource = aws_db_instance.db.master_user_secret[0].secret_arn
    }]
  })
}

resource "aws_iam_instance_profile" "app" {
  name = "cloudbill-app"
  role = aws_iam_role.app.name
}

# ---------- EC2 ----------
data "aws_ssm_parameter" "al2023_arm" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

resource "aws_instance" "app" {
  ami                    = data.aws_ssm_parameter.al2023_arm.value
  instance_type          = "t4g.small"
  subnet_id              = data.aws_subnets.default.ids[0]
  vpc_security_group_ids = [aws_security_group.app.id]
  iam_instance_profile   = aws_iam_instance_profile.app.name
  # 퍼블릭 IP는 밖으로 나가는 용도(SSM, 이미지 받기)뿐이다. 들어오는 포트는 보안 그룹이 전부 막는다.
  associate_public_ip_address = true

  metadata_options {
    http_tokens = "required" # IMDSv2만 허용
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = 8
    encrypted   = true
  }

  # 처음 켤 때 한 번 실행된다. 고치면 EC2를 새로 만든다 (user_data_replace_on_change)
  user_data_replace_on_change = true
  user_data                   = <<-EOF
    #!/bin/bash
    set -e
    dnf install -y docker git mariadb105
    systemctl enable --now docker

    # 메모리 2GB에서 Gradle 빌드가 모자라지 않게 스왑 2GB
    dd if=/dev/zero of=/swapfile bs=1M count=2048
    chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
    echo '/swapfile swap swap defaults 0 0' >> /etc/fstab

    # 배포: 지정한 커밋을 받아 이미지를 만든다. CI가 SSM으로 부른다: cloudbill-deploy <커밋>
    cat > /usr/local/bin/cloudbill-deploy <<'SH'
    #!/bin/bash
    set -euo pipefail
    [ -d /opt/app ] || git clone -q ${local.repo_url} /opt/app
    cd /opt/app
    git fetch -q origin && git checkout -q --force "$1"
    docker build -q -t cloudbill-guard:latest -t "cloudbill-guard:$1" .
    docker image prune -f > /dev/null
    echo "deployed $1"
    SH

    # 실행: 비밀번호는 실행할 때마다 Secrets Manager에서 꺼낸다. 예: cloudbill validate
    cat > /usr/local/bin/cloudbill <<'SH'
    #!/bin/bash
    set -euo pipefail
    export DB_PASSWORD=$(aws secretsmanager get-secret-value --region ap-southeast-2 \
      --secret-id '${aws_db_instance.db.master_user_secret[0].secret_arn}' --query SecretString --output text \
      | python3 -c 'import json,sys; print(json.load(sys.stdin)["password"])')
    # 로그는 화면에도 나오고 CloudWatch 로그 그룹에도 쌓인다 (alerts.tf의 경보가 여기를 본다)
    # cloudbill-data 볼륨: 컨테이너가 끝나도 가짜 CSV와 리포트가 남는다
    exec docker run --rm -v cloudbill-data:/app/data -e DB_PASSWORD -e DB_USERNAME=cloudbill \
      --log-driver awslogs --log-opt awslogs-region=ap-southeast-2 --log-opt awslogs-group=${aws_cloudwatch_log_group.app.name} \
      -e DB_URL='jdbc:mysql://${aws_db_instance.db.address}:3306/cloudbill?rewriteBatchedStatements=true' \
      cloudbill-guard:latest "$@"
    SH
    chmod 755 /usr/local/bin/cloudbill-deploy /usr/local/bin/cloudbill
  EOF

  tags = { Name = "cloudbill-app" }
}

# ---------- GitHub Actions 배포 역할 (OIDC: 저장된 키 없이 main 브랜치만 빌려 쓴다) ----------
locals {
  repo     = "yeopjoonhyun/aws-cloudbill-guard"
  repo_url = "https://github.com/${local.repo}.git"
}

# 계정에 이미 있는 GitHub OIDC 연결을 읽어 온다 (계정당 하나라 새로 만들지 않는다)
data "aws_iam_openid_connect_provider" "github" {
  url = "https://token.actions.githubusercontent.com"
}

resource "aws_iam_role" "deploy" {
  name = "cloudbill-deploy"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Federated = data.aws_iam_openid_connect_provider.github.arn }
      Action    = "sts:AssumeRoleWithWebIdentity"
      Condition = {
        StringEquals = {
          "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
          "token.actions.githubusercontent.com:sub" = "repo:yeopjoonhyun@220882173/aws-cloudbill-guard@1475567006:ref:refs/heads/main"
        }
      }
    }]
  })
}

# 이 EC2 하나에 셸 명령 보내기 + 결과 읽기만 허용
resource "aws_iam_role_policy" "deploy" {
  name = "send-deploy-command"
  role = aws_iam_role.deploy.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect = "Allow"
        Action = "ssm:SendCommand"
        Resource = [
          aws_instance.app.arn,
          "arn:aws:ssm:ap-southeast-2::document/AWS-RunShellScript",
        ]
      },
      { Effect = "Allow", Action = "ssm:GetCommandInvocation", Resource = "*" },
    ]
  })
}

# ---------- 출력 ----------
output "deploy_role_arn" {
  description = "GitHub 저장소 변수 AWS_DEPLOY_ROLE_ARN에 넣는다"
  value       = aws_iam_role.deploy.arn
}

output "instance_id" {
  value = aws_instance.app.id
}

output "db_endpoint" {
  value = aws_db_instance.db.address
}

output "db_secret_arn" {
  value = aws_db_instance.db.master_user_secret[0].secret_arn
}
