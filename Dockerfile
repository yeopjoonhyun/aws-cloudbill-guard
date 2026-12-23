# CloudBill Guard 실행 이미지. 웹 서버가 아니라 명령을 받아 한 번 돌고 끝나는 배치 앱이다.
#   docker build -t cloudbill-guard .
#   docker run --rm --env-file .env cloudbill-guard validate
# 비밀값(.env)은 이미지에 넣지 않고 실행할 때 환경변수로 넘긴다 (.dockerignore에서 제외)

# 1단계: 빌드 (JDK)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon -q dependencies > /dev/null   # 의존성을 먼저 받아 두면 코드만 바뀔 때 다시 받지 않는다
COPY src src
RUN ./gradlew --no-daemon -q bootJar

# 2단계: 실행 (JRE만, 관리자가 아닌 사용자로)
FROM eclipse-temurin:21-jre
WORKDIR /app
# data/는 가짜 CSV와 리포트를 쓰는 곳. 볼륨을 붙이면 이 소유자가 그대로 이어진다
RUN useradd --system --no-create-home app && mkdir data && chown app data
COPY --from=build /app/build/libs/cloudbill-guard-0.0.1-SNAPSHOT.jar app.jar
USER app
ENTRYPOINT ["java", "-jar", "app.jar"]
