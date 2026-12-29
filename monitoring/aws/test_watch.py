import json
import re
import sys
import textwrap
import unittest
from pathlib import Path
from unittest.mock import Mock, patch


class WatchTest(unittest.TestCase):
    def test_alert_and_recovery(self):
        src = Path(__file__).with_name('watch.yaml').read_text().split('ZipFile: |')[1].split('  AllowSNS:')[0]
        env = {}
        sdk = Mock()
        sdk.client.return_value.get_parameter.return_value = {'Parameter':{'Value':'https://hooks.slack.com/services/T/B/TEST'}}
        with patch.dict(sys.modules, boto3=sdk), patch('http.client.HTTPSConnection') as https:
            exec(textwrap.dedent(src), env)
            conn = https.return_value
            resp = conn.getresponse.return_value
            resp.status, resp.read.return_value = 200, b'ok'
            for state in ('ALARM','OK'):
                alarm = dict(AlarmName='cloudbill-watch-heartbeat', NewStateValue=state)
                event = {'Records':[{'Sns':{'Message':json.dumps(alarm)}}]}
                self.assertEqual(env['handler'](event,None),'delivered')
                event = {'detail':{'alarmName':'cloudbill-run-failed','state':{'value':state}}}
                self.assertEqual(env['handler'](event,None),'delivered')
            self.assertEqual(conn.request.call_count,4)
            # 경보 규칙과 복구 절차가 보내는 이름은 모두 문구가 있어야 한다. 없으면 Slack이 조용히 실패한다
            names = re.search(r'alarmName: \[(cloudbill-run-failed.*)\]', Path(__file__).with_name('watch.yaml').read_text())
            for name in names.group(1).split(', ') + ['cloudbill-recovery-failed']:
                event = {'Records':[{'Sns':{'Message':json.dumps(dict(AlarmName=name, NewStateValue='ALARM'))}}]}
                self.assertEqual(env['handler'](event,None),'delivered')
            # 경보가 처음 만들어져 정상이 된 것은 알리지 않는다
            event = {'detail':{'alarmName':'cloudbill-disk-fault','state':{'value':'OK'},'previousState':{'value':'INSUFFICIENT_DATA'}}}
            self.assertIsNone(env['handler'](event,None))
            event = {'detail':{'alarmName':'cloudbill-run-failed','state':{'value':'ALARM'}}}
            resp.status = 403
            with self.assertRaises(RuntimeError):
                env['handler'](event,None)
