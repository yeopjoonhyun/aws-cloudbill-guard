"""Score the deployed predictor functions against seeded three-day spikes."""
import argparse
import csv
import statistics
import sys
from collections import Counter, defaultdict
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "mlops"))
from model import median_alert, predict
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


RATIOS = (1.5, 2, 2.5, 3, 3.5, 4)


def score(folder, seed, mode="baseline"):
    samples = dict(keyed_windows(read_rows(folder, "cur", seed)))
    if list(samples.values()) != list(windows(read_rows(folder, "cur", seed))):
        raise ValueError(f"Input differs from serving windows for seed {seed}")
    predictions = {
        v: {key for key, x in samples.items() if predict(x, v)["anomaly"]}
        for v in (("v1", "v2", "v3") if mode == "holdout" else ("v1", "v2"))
    }
    if mode == "tune":
        costs = {k: (statistics.median(x[:-1]), x[-1]) for k, x in samples.items()}
        for ratio in RATIOS:
            predictions[f"median-{ratio}"] = {
                k for k, (base, today) in costs.items()
                if median_alert(base, today, ratio)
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
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["baseline", "tune", "holdout"], default="baseline")
    mode = parser.parse_args().mode
    first = 201 if mode == "holdout" else 101
    totals = defaultdict(Counter)
    with TemporaryDirectory() as temp:
        folder = Path(temp)
        generator = ROOT / "src/main/java/com/cloudbillguard/fakedata/FakeDataGenerator.java"
        run(["javac", "-d", temp, str(generator), str(Path(__file__).with_name("Generate.java"))], check=True)
        run(["java", "-cp", temp, "Generate", temp, str(first)], check=True, stdout=sys.stderr)
        writer = csv.writer(sys.stdout, lineterminator="\n")
        writer.writerow("seed version TP FP FN TN events_found events first_day_found".split())
        for seed in range(first, first + 50):
            for version, counts in score(folder, seed, mode):
                totals[version].update(counts)
                writer.writerow([seed, version, *counts.values()])
    for version, counts in totals.items():
        print(version, dict(counts), file=sys.stderr)
    if mode == "tune":
        def f1(c):
            return 2 * c["TP"] / (2 * c["TP"] + c["FP"] + c["FN"])

        eligible = [v for v, c in totals.items() if v.startswith("median-")
                    and c["events_found"] >= totals["v1"]["events_found"]
                    and c["first_day_found"] >= 140]
        print("selected:", max(eligible, key=lambda v: f1(totals[v]), default=None),
              file=sys.stderr)


if __name__ == "__main__":
    main()
