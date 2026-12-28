# CloudBill 독립 감시

시드니 cloudbill-watch 스택은 Mac과 독립적으로 실행된다. 로그인한 Mac의 local.cloudbill.heartbeat LaunchAgent가 120초마다 CloudBill/Watch의 MacOnline 지표에 1을 보낸다. CloudWatch는 5분 단위로 3개 평가 구간을 검사하고 누락을 장애로 처리한다. 추가 데이터 조회와 평가 시점에 따라 통지 지연이 달라질 수 있다. 전원 종료, 절전, 로그아웃, 네트워크 단절, AWS 인증 만료는 구분할 수 없다. 최초 생성 때도 수집 지연으로 경보가 잠시 발생할 수 있다.

- 상태 신호 경보는 SNS → Lambda → Slack으로 전달된다.
- 시드니 cloudbill-run-failed 경보가 생성되면 EventBridge가 상태 변경을 같은 Lambda로 전달한다. 기존 이메일 경로는 유지한다.
- 로컬 Colima나 모델 서버는 이 스택에 포함되지 않는다. Mac이 꺼지면 로컬 작업은 멈춘다.
- 웹훅은 별도 SSM SecureString /cloudbill-watch/slack 에 있다. 스택 삭제 시 자동으로 사라지지 않는다.
- 상태 신호 재등록은 python3 monitoring/aws/watch.py heartbeat, 연결 점검은 python3 monitoring/aws/watch.py test로 한다. deploy는 최초 설치 전용이다.
- 중지할 때는 AWS 계정과 리전을 확인한 뒤 cloudbill-watch 스택을 먼저 삭제하고 삭제 완료 후 LaunchAgent를 해제한다. 관련 plist와 전용 SSM 파라미터도 별도로 정리한다. 앱 Terraform과 수명 주기가 다르다.
