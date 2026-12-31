"""복구 스크립트와 측정 계산 확인. AWS와 Docker에 접속하지 않는다.
  python3 -m unittest scripts/test_recovery.py
"""
import os
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import recovery_lab as lab  # noqa: E402

RECOVERY = HERE.parent / 'infra/recovery'


def run(script, *args, **stubs):
    """진짜 명령 대신 이름과 인자만 적는 가짜 명령으로 스크립트를 돌린다."""
    with tempfile.TemporaryDirectory() as d:
        log = Path(d, 'log')
        for name in ('docker', 'systemctl', 'journalctl', 'dnf', 'cloudbill', 'df'):
            stub = Path(d, name)
            stub.write_text(f'#!/bin/bash\necho "{name} $*" >> "{log}"\n{stubs.get(name, "")}\n')
            stub.chmod(0o755)
        p = subprocess.run(['/bin/bash', str(script), *args], capture_output=True, text=True,
                           env={'PATH': f'{d}:{os.environ["PATH"]}'})
        return p.returncode, log.read_text() if log.exists() else ''


class Repair(unittest.TestCase):
    def test_disk_keeps_app_image_and_data(self):
        code, log = run(RECOVERY / 'repair.sh', 'disk')
        self.assertEqual(code, 0)
        self.assertIn('docker image prune -f', log)
        for line in log.splitlines():
            self.assertNotRegex(line, r'volume|system prune|image prune.*(-a|--all)|rmi')

    def test_docker_start_failure_is_reported(self):
        code, _ = run(RECOVERY / 'repair.sh', 'docker', systemctl='[ "$1" = start ] && exit 1; exit 0')
        self.assertNotEqual(code, 0)

    def test_unknown_fault_does_nothing(self):
        self.assertEqual(run(RECOVERY / 'repair.sh', 'other'), (2, ''))


class Check(unittest.TestCase):
    def test_disk_limit(self):
        for used, good in ((79, True), (80, False)):
            code, _ = run(RECOVERY / 'check.sh', 'disk', df=f'printf "Use%%\\n {used}%%\\n"')
            self.assertEqual(code == 0, good, used)

    def test_missing_app_image_fails(self):
        self.assertNotEqual(run(RECOVERY / 'check.sh', 'disk', df='echo 50%', docker='exit 1')[0], 0)

    def test_docker_needs_app_to_run(self):
        self.assertEqual(run(RECOVERY / 'check.sh', 'docker')[0], 0)
        self.assertNotEqual(run(RECOVERY / 'check.sh', 'docker', cloudbill='exit 1')[0], 0)


class Fault(unittest.TestCase):
    def test_refuses_outside_lab_server(self):
        self.assertEqual(run(HERE / 'recovery-fault.sh', 'docker'), (2, ''))


class Ssm(unittest.TestCase):
    def test_success_output_has_no_stderr(self):
        # systemctl mask는 성공해도 stderr에 글을 남긴다. 섞이면 마지막 줄의 고장 시각을 못 읽는다
        err = 'Created symlink /run/systemd/system/docker.service -> /dev/null.'
        def aws(_, command, *args):
            return {'send-command': {'Command': {'CommandId': 'c'}},
                    'list-command-invocations': {'CommandInvocations': [{
                        'Status': 'Success',
                        'CommandPlugins': [{'Output': f'123\n----------ERROR-------\n{err}'}]}]},
                    'get-command-invocation': {'Status': 'Success', 'StandardOutputContent': '123\n',
                                               'StandardErrorContent': err}}[command]
        with mock.patch.object(lab, 'aws', aws), mock.patch.object(lab.time, 'sleep'):
            self.assertEqual(lab.ssm('i', lab.HEALTHY), (True, '123'))


class Measure(unittest.TestCase):
    def test_baseline_really_runs_the_app(self):
        # check.sh docker는 Docker가 꺼져 있으면 앱을 실행하기 전에 끝난다
        sent = []
        with mock.patch.object(lab, 'send', lambda _, *c: sent.append(c) or (False, ''), create=True), \
                mock.patch.object(lab, 'wait', return_value=None):
            lab.measure('baseline', 'docker', 'a', 'i', 0)
        self.assertEqual(sent, [('cloudbill validate',)])

    def test_first_alarm_after_fault(self):
        at = lambda s: datetime.fromtimestamp(s, timezone.utc).isoformat()
        items = [dict(Timestamp=at(300), HistorySummary='Alarm updated from OK to ALARM'),
                 dict(Timestamp=at(200), HistorySummary='Alarm updated from OK to ALARM'),
                 dict(Timestamp=at(150), HistorySummary='Alarm updated from ALARM to OK'),
                 dict(Timestamp=at(50), HistorySummary='Alarm updated from OK to ALARM')]
        self.assertEqual(lab.first_alarm(items, 100), 200)
        self.assertIsNone(lab.first_alarm(items, 400))

    def test_summary_counts_failures(self):
        row = dict(fault='disk', mode='auto', detect_s='120', repair_s='30', success='yes')
        table = lab.summary([row, {**row, 'repair_s': '50'}, {**row, 'repair_s': '', 'success': 'no'}])
        self.assertIn('| disk | auto | 2/3 | 120 (120~120) | 40 (30~50) |', table)


if __name__ == '__main__':
    unittest.main()
