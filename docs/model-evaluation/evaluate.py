"""Score the deployed predictor functions against seeded three-day spikes."""
import csv
import sys
from collections import Counter, defaultdict
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "mlops"))
from model import predict
from windows import windows


def read_rows(folder, kind, seed):
    with (folder / f"fake_{kind}_seed{seed}.csv").open(encoding="utf-8-sig") as f:
        yield from csv.DictReader(f)


def keyed_windows(rows):
    """Keep account/product/day for scoring, without sending identifiers to predict."""
    costs = defaultdict(lambda: defaultdict(Decimal))
    for row in rows:
        if row["line_item_line_item_type"] == "Usage":
            group = row["line_item_usage_account_id"], row["line_item_product_code"]
            day = date.fromisoformat(row["line_item_usage_start_date"][:10])
            costs[group][day] += Decimal(row["line_item_unblended_cost"])
    for group, days in costs.items():
        for end in sorted(days):
            dates = [end - timedelta(days=i) for i in range(7, -1, -1)]
            if all(d in days for d in dates):
                yield (*group, end), [float(days[d]) for d in dates]


def score(folder, seed):
    samples = dict(keyed_windows(read_rows(folder, "cur", seed)))
    if list(samples.values()) != list(windows(read_rows(folder, "cur", seed))):
        raise ValueError(f"Input differs from serving windows for seed {seed}")
    predictions = {
        v: {key for key, x in samples.items() if predict(x, v)["anomaly"]}
        for v in ("v1", "v2")
    }
    starts = [(r["account_id"], r["note"].split()[0], date.fromisoformat(r["usage_date"]))
              for r in read_rows(folder, "answer_key", seed) if r["error_type"] == "SPIKE"]
    events = [{(a, p, t + timedelta(days=i)) for i in range(3)} for a, p, t in starts]
    actual = set().union(*events)
    if len(events) != 3 or len(actual) != 9 or not actual <= samples.keys():
        raise ValueError(f"Missing or overlapping labels for seed {seed}")
    for version, alerts in predictions.items():
        yield version, dict(TP=len(alerts & actual), FP=len(alerts - actual),
                            FN=len(actual - alerts), TN=len(samples.keys() - actual - alerts),
                            events_found=sum(bool(alerts & e) for e in events),
                            events=len(events), first_day_found=len(alerts.intersection(starts)))


def main():
    totals = defaultdict(Counter)
    with TemporaryDirectory() as temp:
        folder = Path(temp)
        generator = ROOT / "src/main/java/com/cloudbillguard/fakedata/FakeDataGenerator.java"
        run(["javac", "-d", temp, str(generator), str(Path(__file__).with_name("Generate.java"))], check=True)
        run(["java", "-cp", temp, "Generate", temp], check=True, stdout=sys.stderr)
        writer = csv.writer(sys.stdout, lineterminator="\n")
        writer.writerow("seed version TP FP FN TN events_found events first_day_found".split())
        for seed in range(101, 151):
            for version, counts in score(folder, seed):
                totals[version].update(counts)
                writer.writerow([seed, version, *counts.values()])
    for version, counts in totals.items():
        print(version, dict(counts), file=sys.stderr)


if __name__ == "__main__":
    main()
