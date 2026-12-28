import json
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
            resp.status = 403
            with self.assertRaises(RuntimeError):
                env['handler'](event,None)
