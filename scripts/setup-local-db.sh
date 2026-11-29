#!/usr/bin/env bash
# 로컬 MySQL에 cloudbill DB와 앱 전용 사용자를 만들고 .env를 쓴다. 여러 번 실행해도 안전하다.
# 실행: ./scripts/setup-local-db.sh   (root 비밀번호를 한 번 물어본다)
set -euo pipefail
cd "$(dirname "$0")/.."

MYSQL=$(command -v mysql || echo /usr/local/mysql/bin/mysql)
# 비밀번호 정책(대·소문자, 숫자, 특수문자)을 통과하도록 앞뒤에 고정 글자를 붙인다
PW="Cb_$(openssl rand -hex 12)_X9"

"$MYSQL" -u root -p <<SQL
CREATE DATABASE IF NOT EXISTS cloudbill CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS cloudbill_test CHARACTER SET utf8mb4;
CREATE USER IF NOT EXISTS 'cloudbill'@'localhost' IDENTIFIED BY '$PW';
ALTER USER 'cloudbill'@'localhost' IDENTIFIED BY '$PW';
GRANT ALL PRIVILEGES ON cloudbill.* TO 'cloudbill'@'localhost';
GRANT ALL PRIVILEGES ON cloudbill_test.* TO 'cloudbill'@'localhost';
SQL

# DB 작업이 성공했을 때만 여기까지 온다 (set -e)
# .env에 이미 있는 다른 값(ANTHROPIC_API_KEY 등)은 남기고 DB_로 시작하는 줄만 새로 쓴다
touch .env
grep -v '^DB_' .env > .env.tmp || true
mv .env.tmp .env
cat >> .env <<EOF
DB_URL=jdbc:mysql://localhost:3306/cloudbill?rewriteBatchedStatements=true
DB_TEST_URL=jdbc:mysql://localhost:3306/cloudbill_test?rewriteBatchedStatements=true
DB_USERNAME=cloudbill
DB_PASSWORD=$PW
EOF
chmod 600 .env
echo "완료: .env를 만들었습니다. 다음: set -a; source .env; set +a; ./gradlew bootRun"
