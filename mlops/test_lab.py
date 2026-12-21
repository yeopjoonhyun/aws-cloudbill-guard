import http.client
import json
import threading
import unittest
import model
from windows import windows


class Lab(unittest.TestCase):
    def test_windows(self):
        def day(i, account="a", cost="10"):
            return dict(line_item_line_item_type="Usage", line_item_usage_account_id=account,
                        line_item_product_code="EC2", line_item_usage_start_date=f"2026-11-{i:02}T00:00:00Z",
                        line_item_unblended_cost=cost)
        rows = [day(i) for i in range(1,9)] + [day(8,"b"),day(8),day(10)]
        self.assertEqual(list(windows(rows)), [[10]*7+[20]])

    def test_stable(self):
        for v in ("v1","v2"):
            self.assertFalse(model.predict([10]*8,v)["anomaly"])
            self.assertFalse(model.predict([0]*7+[.3],v)["anomaly"])
            self.assertTrue(model.predict([10]*7+[20],v)["anomaly"])

    def test_v3_thresholds(self):
        for history, cost, expected in [
            ([0]*7, .49, False), ([0]*7, .50, True),
            ([10]*7, 24.99, False), ([10]*6+[100], 25, True),
            ([10]*7, 20, False), ([10]*5+[30, 30], 30, True),
        ]:
            result = model.predict(history + [cost], "v3")
            self.assertEqual(result["anomaly"], expected)
            self.assertEqual(result["score"] >= 1, expected)

    def test_invalid(self):
        for x in (True, -1, float("nan"),"4",None):
            with self.assertRaises(ValueError):
                model.predict([1]*7+[x],"v1")

    def test_http_versions(self):
        original = model.VERSION
        self.addCleanup(setattr, model, "VERSION", original)
        observations = []
        for v in ("v1","v2","v3","v1"):
            model.VERSION = v
            model.counts.clear()
            model.elapsed = 0.
            with model.HTTPServer(("127.0.0.1",0),model.Handler) as server:
                thread = threading.Thread(target=server.serve_forever, args=(.01,))
                thread.start()
                try:
                    c = http.client.HTTPConnection(*server.server_address,timeout=3)
                    c.request("POST",model.PATH,json.dumps({"instances":[[10]*6+[100,25]]}))
                    result = json.load(c.getresponse())
                    self.assertEqual(result["version"],v)
                    observations.append(result["predictions"][0]["anomaly"])
                    c.request("POST",model.PATH,'{"instances":[[]]}')
                    r = c.getresponse()
                    self.assertEqual(r.status,400)
                    r.read()
                    c.request("GET","/metrics")
                    body = c.getresponse().read().decode()
                    for name in ("inference_seconds_count","rejected_total"):
                        self.assertIn('cloudbill_'+name+'{version="'+v+'"} 1\n',body)
                    c.close()
                finally:
                    server.shutdown()
                    thread.join()
        print("v1 -> v2 -> v3 -> v1:", observations)
        self.assertEqual(observations,[False,True,True,False])
