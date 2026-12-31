"""고장을 한 번 내고 감지·복구 시간을 잰다. 진행 순서는 docs/recovery/README.md

  python3 scripts/recovery_lab.py baseline docker|disk   지금 경보가 놓치는지 (recovery_stage=off)
  python3 scripts/recovery_lab.py manual docker|disk     사람이 고치기 (watch)
  python3 scripts/recovery_lab.py auto docker|disk       자동 복구 (auto)
  python3 scripts/recovery_lab.py stuck docker|disk      못 고치는 고장에서 알림이 오는지 (auto)
  python3 scripts/recovery_lab.py summary                결과 표
"""
import csv
import json
import statistics
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
RESULTS = ROOT / 'docs/recovery/results.csv'
INJECT, HEALTHY, CHECK = HERE / 'recovery-fault.sh', HERE / 'recovery-healthy.sh', ROOT / 'infra/recovery/check.sh'
FIELDS = ['when', 'mode', 'fault', 'detect_s', 'repair_s', 'success', 'note']
FIX = {
    'docker': 'sudo systemctl start docker.socket docker.service',
    'disk': 'df -h /\n  sudo docker image prune -f && sudo docker builder prune -f',
}


def aws(*args):
    out = subprocess.run(['aws', '--region', 'ap-southeast-2', '--output', 'json', *args],
                         check=True, stdout=subprocess.PIPE, text=True).stdout
    return json.loads(out) if out.strip() else {}


def send(instance, *commands):
    """서버에서 명령을 돌리고 (성공 여부, 출력)을 돌려준다. 성공이면 stdout만, 실패면 stderr까지."""
    params = json.dumps({'commands': commands})
    cid = aws('ssm', 'send-command', '--instance-ids', instance, '--document-name', 'AWS-RunShellScript',
              '--parameters', params)['Command']['CommandId']
    for _ in range(200):
        time.sleep(3)
        found = aws('ssm', 'list-command-invocations', '--command-id', cid)['CommandInvocations']
        if found and found[0]['Status'] not in ('Pending', 'InProgress', 'Delayed'):
            inv = aws('ssm', 'get-command-invocation', '--command-id', cid, '--instance-id', instance)
            ok = inv['Status'] == 'Success'
            return ok, (inv['StandardOutputContent'] + ('' if ok else inv['StandardErrorContent'])).strip()
    return False, '10분 안에 끝나지 않았다'


def ssm(instance, path, arg=''):
    return send(instance, f'set -- {arg}', path.read_text())


def state(alarm):
    found = aws('cloudwatch', 'describe-alarms', '--alarm-names', alarm)['MetricAlarms']
    return found[0]['StateValue'] if found else None


def first_alarm(items, since):
    """경보 기록에서 since 이후 처음 ALARM이 된 시각(초). 없으면 None."""
    times = [datetime.fromisoformat(i['Timestamp']).timestamp() for i in items
             if i['HistorySummary'].endswith('to ALARM')]
    return min((t for t in times if t >= since), default=None)


def alarm_time(alarm, since):
    return first_alarm(aws('cloudwatch', 'describe-alarm-history', '--alarm-name', alarm, '--history-item-type',
                           'StateUpdate', '--start-date', str(int(since)))['AlarmHistoryItems'], since)


def wait(what, probe, limit):
    print(f'{what} 기다리는 중 (최대 {limit // 60}분)', flush=True)
    end = time.time() + limit
    while time.time() < end:
        value = probe()
        if value:
            return value
        time.sleep(10)
    return None


def healthy_time(instance):
    text = ssm(instance, HEALTHY)[1]
    return int(text) if text.isdigit() else None


def save(**row):
    new = not RESULTS.exists()
    with RESULTS.open('a', newline='') as f:
        w = csv.DictWriter(f, FIELDS)
        if new:
            w.writeheader()
        w.writerow({'when': datetime.now().isoformat(timespec='seconds'), **row})
    print(row)


def middle(rows, key):
    values = [float(r[key]) for r in rows if r[key]]
    return f'{statistics.median(values):.0f} ({min(values):.0f}~{max(values):.0f})' if values else '-'


def summary(rows):
    lines = ['| 고장 | 방식 | 성공 | 감지(초) 중앙값(최소~최대) | 복구(초) 중앙값(최소~최대) |', '|---|---|---|---|---|']
    for fault in FIX:
        for mode in ('manual', 'auto'):
            got = [r for r in rows if r['fault'] == fault and r['mode'] == mode]
            if got:
                ok = sum(r['success'] == 'yes' for r in got)
                lines.append(f"| {fault} | {mode} | {ok}/{len(got)} | {middle(got, 'detect_s')} | {middle(got, 'repair_s')} |")
    return '\n'.join(lines)


def ready(mode, fault, alarm, instance):
    """스위치가 실험과 맞고 서버가 정상일 때만 고장을 낸다."""
    if mode == 'baseline':
        if state(f'cloudbill-{fault}-fault'):
            sys.exit('recovery_stage=off 상태에서 실행한다')
    else:
        want = 'DISABLED' if mode == 'manual' else 'ENABLED'
        if aws('events', 'describe-rule', '--name', f'cloudbill-recover-{fault}')['State'] != want:
            sys.exit(f'연결 규칙이 {want}가 아니다. recovery_stage를 확인한다')
    if state(alarm) != 'OK':
        sys.exit(f'{alarm} 경보가 OK가 아니다. 정상으로 돌아온 뒤 실행한다')
    ok, text = ssm(instance, CHECK, fault)
    if not ok:
        sys.exit(f'시작 전 확인 실패:\n{text}')


def measure(mode, fault, alarm, instance, broken):
    """고장 난 뒤를 지켜보고 결과 한 줄을 만든다."""
    row = dict(mode=mode, fault=fault, detect_s='', repair_s='', success='', note='')
    if mode == 'baseline':
        ran, _ = send(instance, 'cloudbill validate')  # 고장 난 채로 앱을 한 번 실행한다
        row['note'] = f"앱 실행 {'성공' if ran else '실패'}, 경보 "
    seen = wait(alarm, lambda: alarm_time(alarm, broken), 900)
    if not seen:
        row['note'] += '15분 동안 안 울림'
        row['success'] = '' if mode == 'baseline' else 'no'
        return row
    row['detect_s'] = round(seen - broken)
    print(f"경보 {datetime.fromtimestamp(seen):%H:%M:%S} (고장 후 {row['detect_s']}초)", flush=True)
    if mode == 'baseline':
        row['note'] += '울림'
        return row

    if mode == 'stuck':
        late = wait('예비 경보', lambda: alarm_time(f'cloudbill-{fault}-stuck', broken), 1200)
        runs = [r for r in aws('ssm', 'describe-automation-executions', '--filters',
                               'Key=DocumentNamePrefix,Values=cloudbill-recover')['AutomationExecutionMetadataList']
                if datetime.fromisoformat(r['ExecutionStartTime']).timestamp() >= broken]
        row['note'] = (f"복구 절차 {runs[0]['AutomationExecutionStatus'] if runs else '실행 안 됨'}, "
                       f"예비 경보 {f'{late - broken:.0f}초' if late else '안 울림'}. 메일과 Slack 수신은 직접 확인")
        return row

    if mode == 'manual':
        print(f'이제 다른 터미널에서 서버에 접속해 고친다:\n  aws ssm start-session --region ap-southeast-2 '
              f'--target {instance}\n  {FIX[fault]}', flush=True)
    healthy = wait('정상 복귀', lambda: healthy_time(instance), 1200)
    row['success'] = 'no'
    if healthy:
        row['repair_s'] = round(healthy - seen)
        wait('경보 해제', lambda: state(alarm) == 'OK', 600)
        if ssm(instance, CHECK, fault)[0]:
            row['success'] = 'yes'
    return row


def main(mode, fault):
    instance = subprocess.run(['terraform', f'-chdir={ROOT}/infra', 'output', '-raw', 'instance_id'],
                              check=True, stdout=subprocess.PIPE, text=True).stdout
    alarm = 'cloudbill-run-failed' if mode == 'baseline' else f'cloudbill-{fault}-fault'
    ready(mode, fault, alarm, instance)
    try:
        ok, text = ssm(instance, INJECT, fault + ('-stuck' if mode == 'stuck' else ''))
        if not ok:
            sys.exit(f'고장 내기 실패:\n{text}')
        broken = int(text.split()[-1])
        print(f'고장 {datetime.fromtimestamp(broken):%H:%M:%S}', flush=True)
        save(**measure(mode, fault, alarm, instance, broken))
    finally:  # 중간에 멈춰도 서버를 고장 난 채로 두지 않는다
        if not ssm(instance, INJECT, 'reset')[0]:
            print('정상으로 되돌리기 실패. 서버를 직접 확인한다', file=sys.stderr)


if __name__ == '__main__':
    if sys.argv[1:] == ['summary']:
        print(summary(list(csv.DictReader(RESULTS.open()))))
    elif len(sys.argv) == 3 and sys.argv[1] in ('baseline', 'manual', 'auto', 'stuck') and sys.argv[2] in FIX:
        main(*sys.argv[1:])
    else:
        sys.exit(__doc__)
