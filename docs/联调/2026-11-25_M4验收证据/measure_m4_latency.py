#!/usr/bin/env python3
"""Measure isolated loopback timings with real Ollama, not a production SLA claim."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from math import ceil
import json
import threading
import time
from types import SimpleNamespace

from verify_m4 import HERE, Run, prev, require


def stats(samples):
    if not samples:
        return {'samples': 0}
    ordered = sorted(samples)
    return {'samples': len(samples), 'p50Seconds': ordered[ceil(0.5 * len(samples)) - 1],
            'p95Seconds': ordered[ceil(0.95 * len(samples)) - 1], 'maxSeconds': ordered[-1]}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--warm-runs', type=int, default=20, choices=range(1, 41), metavar='1-40')
    p.add_argument('--parallel', type=int, default=10, choices=range(1, 11), metavar='1-10')
    args = p.parse_args()
    config = SimpleNamespace(timeout=75, mode='real', expect_model_version='qwen3:4b-instruct-2507-q4_K_M',
                             period=7, scenario='sparse', model_condition='real')
    date_end = datetime.now(prev.SHANGHAI).date()
    fixture = Run(config)
    tokens = []
    result = {'scope': 'isolated Windows demo, warmed GPU and real loopback MySQL/Ollama; no production SLA assertion',
              'warmSeries': [], 'parallelSeries': [], 'errors': []}

    def action(token, period):
        r = Run(config)
        data = r.call('report generation', 'POST', '/ai/reports', token, {'periodDays': period})
        duration = r.evidence['http'][-1]['elapsedSeconds']
        detail = r.call('read and verify summary', 'GET', f"/ai/reports/{data['id']}", token)
        if data['status'] == 'SUCCESS':
            require(detail['summaryJson']['validDays'] == 3 and detail['summaryJson']['periodDays'] == period,
                    'performance fixture returned wrong summary')
            r.verify_text(data, detail['summaryJson'])
        r.call('delete generated report', 'DELETE', f"/ai/reports/{data['id']}", token)
        return {'seconds': duration, 'status': data['status'], 'periodDays': period}

    probe_path = f'/stats/intake?from={date_end - timedelta(days=6)}&to={date_end}'

    def probes(token, stop=None):
        r = Run(config)
        i = 0
        while i < 80 and (i < 20 if stop is None else not stop.is_set()):
            r.call('statistics', 'GET', probe_path, token)
            r.call('consent', 'GET', '/ai/consent', token)
            i += 1
            time.sleep(0.15)
        return {key: [row['elapsedSeconds'] for row in r.evidence['http'] if row['step'] == key]
                for key in ('statistics', 'consent')}

    try:
        for i in range(args.parallel):
            token, _ = fixture.account(f'performance synthetic {i + 1}')
            fixture.call('grant', 'POST', '/ai/consent', token, {'scope': prev.SCOPE})
            fixture.seed(token)
            tokens.append(token)
        # Warm-up discarded, with explicit success check before the timed series.
        require(action(tokens[0], 7)['status'] == 'SUCCESS', 'real warmup was not successful')
        for i in range(args.warm_runs):
            result['warmSeries'].append(action(tokens[0], (7, 30)[i % 2]))
        result['baselineProbe'] = probes(tokens[0])
        stop = threading.Event()
        with ThreadPoolExecutor(max_workers=args.parallel + 1) as pool:
            probe = pool.submit(probes, tokens[0], stop)
            try:
                futures = [pool.submit(action, token, (7, 30)[i % 2]) for i, token in enumerate(tokens)]
                result['parallelSeries'] = [f.result() for f in futures]
            finally:
                stop.set()
                result['concurrentProbe'] = probe.result()
    except prev.VerificationError as exc:
        result['errors'].append(str(exc))
    except Exception as exc:
        result['errors'].append(type(exc).__name__)
    finally:
        for token in tokens:
            try:
                fixture.call('logout synthetic account', 'POST', '/auth/logout', token)
            except Exception:
                pass
        result['warm'] = stats([s['seconds'] for s in result['warmSeries']])
        result['parallel'] = stats([s['seconds'] for s in result['parallelSeries']])
        result['probes'] = {
            setting: {k: stats(v) for k, v in result.get(setting, {}).items()}
            for setting in ('baselineProbe', 'concurrentProbe')}
        result['allGenerationsSucceeded'] = (not result['errors'] and len(result['warmSeries']) == args.warm_runs and
            len(result['parallelSeries']) == args.parallel and
            all(s['status'] == 'SUCCESS' and s['seconds'] <= 60 for s in [*result['warmSeries'], *result['parallelSeries']]))
        result['warmP95AtMost45Seconds'] = bool(result['warmSeries'] and result['warm']['p95Seconds'] <= 45)
        (HERE / 'latency.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: result[k] for k in ('warm', 'parallel', 'probes', 'errors', 'allGenerationsSucceeded', 'warmP95AtMost45Seconds')}, ensure_ascii=False))
    return 0 if result['allGenerationsSucceeded'] and result['warmP95AtMost45Seconds'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
