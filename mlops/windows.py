"""Convert the project's synthetic CUR CSV to KServe batches. No identifiers sent."""
import csv
import datetime as dt
import json
import sys
from collections import defaultdict
from decimal import Decimal


def windows(rows):
    groups = defaultdict(lambda: defaultdict(Decimal))
    for r in rows:
        if r['line_item_line_item_type'] != 'Usage':
            continue
        group = r['line_item_usage_account_id'], r['line_item_product_code']
        day = dt.datetime.fromisoformat(r['line_item_usage_start_date'].replace('Z','+00:00')).astimezone(dt.timezone.utc).date()
        groups[group][day] += Decimal(r['line_item_unblended_cost'])
    for days in groups.values():
        for end in sorted(days):
            dates = [end-dt.timedelta(days=i) for i in reversed(range(8))]
            if all(d in days for d in dates):
                yield [float(days[d]) for d in dates]


if __name__ == '__main__':
    import itertools
    with open(sys.argv[1], encoding='utf-8-sig', newline='') as f:
        data = windows(csv.DictReader(f))
        while batch := list(itertools.islice(data, 256)):
            print(json.dumps(dict(instances=batch), allow_nan=False))
