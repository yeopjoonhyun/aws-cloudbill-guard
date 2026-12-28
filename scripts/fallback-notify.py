"""Forward local Alertmanager webhook receipts to the signed-in Mac user."""
import getpass
import http.client
import ssl
import json
import re
import tempfile
from datetime import datetime, timezone
import os
import plistlib
import shutil
import subprocess
import sys
from pathlib import Path

label = 'local.cloudbill.fallback-notify'
home = Path.home() / 'Library'
folder = home / 'Application Support' / label
plist = home / 'LaunchAgents' / (label + '.plist')
domain = f'gui/{os.getuid()}'
messages = {
    'CloudBillFallbackQwen': 'Muse 실패 → Qwen3.6 사용',
    'CloudBillFallbackSQL': 'Muse와 Qwen3.6 실패 → SQL 요약 사용',
    'CloudBillFallbackInvalid': '15분 검증 실패율 20% 이상',
    'CloudBillFallbackDown': '지표 수집기 1분 이상 중단',
    'CloudBillFallbackTest': '알림 전달 테스트',
}


def post_slack(url, text):
    if not re.fullmatch(r'https://hooks[.]slack[.]com/services/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+', url):
        raise ValueError('Slack Incoming Webhook 주소 형식 확인')
    context = ssl.create_default_context()
    if Path("/etc/ssl/cert.pem").is_file():
        context.load_verify_locations("/etc/ssl/cert.pem")
    conn = http.client.HTTPSConnection("hooks.slack.com", timeout=8, context=context)
    try:
        conn.request('POST', url.removeprefix('https://hooks.slack.com'),
                     json.dumps({'text': text}), {'Content-Type': 'application/json'})
        response = conn.getresponse()
        if response.status != 200 or response.read(100).strip() != b'ok':
            raise OSError(f'Slack HTTP {response.status}')
    finally:
        conn.close()


def configure():
    folder.mkdir(parents=True, exist_ok=True)
    url = getpass.getpass('Slack Incoming Webhook URL (입력 숨김): ').strip()
    post_slack(url, 'CloudBill Guard · 장애 및 해제 알림 연결 테스트')
    with tempfile.NamedTemporaryFile(mode='w', dir=folder, delete=False) as f:
        json.dump({'url': url, 'since': datetime.now(timezone.utc).timestamp()}, f)
    os.replace(f.name, folder / 'slack.json')
    print('Slack 연결 테스트 성공')


def deliver(lines, slack):
    cursor = folder / ('slack-cursor' if slack else 'cursor')
    previous = cursor.read_text() if cursor.exists() else ''
    for line in lines:
        fields = line.split()
        if len(fields) != 4:
            continue
        stamp, status, name, start = fields
        if name not in messages or status not in ('firing', 'resolved') or stamp <= previous:
            continue
        title = 'CloudBill · ' + ('경보' if status == 'firing' else '경보 해제')
        if slack:
            if datetime.fromisoformat(stamp).timestamp() < slack['since']:
                continue
            post_slack(slack['url'], f'*{title}* · {messages[name]}\n{name} · {stamp}')
        else:
            subprocess.run(['/usr/bin/osascript', '-e', 'on run argv', '-e',
                'display notification (item 1 of argv) with title (item 2 of argv) sound name "Glass"',
                '-e', 'end run', '--', messages[name], title], check=True, timeout=10)
        print('slack' if slack else 'mac', line, flush=True)
        cursor.write_text(stamp)
        previous = stamp


def poll(kubectl):
    lines = subprocess.check_output([kubectl, '--context', 'colima-cloudbill', '-n', 'monitoring',
        'logs', 'deploy/cloudbill-notify', '--timestamps', '--since=1h', '--tail=500'],
        text=True, timeout=12, stderr=subprocess.PIPE).splitlines()
    config = folder / 'slack.json'
    try:
        deliver(lines, None)
    finally:
        if config.exists():
            try:
                deliver(lines, json.loads(config.read_text()))
            except Exception as error:
                print('Slack 전송 실패, 다음 주기에 재시도', type(error).__name__, file=sys.stderr)


if __name__ == '__main__':
    action = sys.argv[1]
    if action == 'slack':
        try:
            configure()
        except Exception as error:
            sys.exit('Slack 등록 실패. 주소와 네트워크 확인 (' + type(error).__name__ + ')')
        action = 'install'
    if action == 'slack-remove':
        (folder / 'slack.json').unlink(missing_ok=True)
        sys.exit()
    if action == 'poll':
        try:
            poll(sys.argv[2])
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            # The local VM may be intentionally stopped between lab sessions.
            if error.cmd[0] != sys.argv[2]:
                raise
            sys.exit(1)
    elif action in ('install', 'remove'):
        subprocess.run(['launchctl', 'bootout', domain + '/' + label], stderr=subprocess.DEVNULL)
        if action == 'remove':
            plist.unlink(missing_ok=True)
            sys.exit()
        folder.mkdir(parents=True, exist_ok=True)
        plist.parent.mkdir(parents=True, exist_ok=True)
        script = folder / 'notify.py'
        shutil.copyfile(__file__, script)
        plist.write_bytes(plistlib.dumps(dict(Label=label, RunAtLoad=True, StartInterval=15,
            ProgramArguments=[sys.executable, str(script), 'poll', shutil.which('kubectl')],
            StandardOutPath=str(folder / 'events.log'), StandardErrorPath=str(folder / 'errors.log'))))
        subprocess.run(['launchctl', 'bootstrap', domain, str(plist)], check=True)
