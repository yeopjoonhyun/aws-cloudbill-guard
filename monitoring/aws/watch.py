"""Manage the independent CloudBill Slack watcher from macOS."""
import json
import os
import plistlib
import shutil
import subprocess
import sys
import tempfile
import re
from pathlib import Path

region = 'ap-southeast-2'
stack = 'cloudbill-watch'
label = 'local.cloudbill.heartbeat'
folder = Path.home() / 'Library'
agent = folder / 'LaunchAgents' / (label + '.plist')
domain = f'gui/{os.getuid()}'
aws = shutil.which('aws')
beat = [aws, '--region', region, 'cloudwatch', 'put-metric-data',
        '--namespace', 'CloudBill/Watch', '--metric-name', 'MacOnline', '--value', '1']


def call(*args, data=None):
    proc = subprocess.run([aws, '--region', region, *args], input=data, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE if data else None)
    if proc.returncode:
        sys.exit(f'AWS {args[0]} {args[1]} failed')
    return proc.stdout.strip()


def install():
    subprocess.run(beat, check=True)
    agent.parent.mkdir(parents=True, exist_ok=True)
    agent.write_bytes(plistlib.dumps(dict(Label=label, ProgramArguments=beat,
        RunAtLoad=True, StartInterval=120)))
    subprocess.run(['launchctl','bootout',domain+'/'+label],stderr=subprocess.DEVNULL)
    subprocess.run(['launchctl','bootstrap',domain,str(agent)],check=True)


def deploy():
    url = json.loads((folder/'Application Support/local.cloudbill.fallback-notify/slack.json').read_text())['url']
    if not url.startswith('https://hooks.slack.com/services/'):
        sys.exit('Check Slack configuration')
    with tempfile.NamedTemporaryFile(mode='w') as tmp:
        json.dump(dict(Name='/cloudbill-watch/slack',Type='SecureString',Value=url),tmp)
        tmp.flush()
        proc = subprocess.run([aws,'--region',region,'ssm','put-parameter','--cli-input-json','file://'+tmp.name],
                              capture_output=True,text=True)
        if proc.returncode:
            err = re.search(r'[(]([A-Za-z]+)[)]',proc.stderr)
            sys.exit(err.group(1) if err else 'SSM parameter creation failed')
    install()
    call('cloudformation','create-stack','--stack-name',stack,'--capabilities','CAPABILITY_IAM',
         '--template-body','file://'+str(Path(__file__).with_name('watch.yaml').resolve()))


if __name__ == '__main__':
    action = sys.argv[1]
    if action == 'deploy':
        deploy()
    elif action == 'heartbeat':
        install()
    elif action == 'test':
        topic = call('cloudformation','describe-stacks','--stack-name',stack,'--query',
                     "Stacks[0].Outputs[?OutputKey=='Topic'].OutputValue | [0]",'--output','text')
        print(call('sns','publish','--topic-arn',topic,'--message',
                   json.dumps(dict(AlarmName='cloudbill-watch-test',NewStateValue='ALARM'))))
