#!/usr/bin/env python3
"""Only for this isolated MySQL demo: verify 1,000 saved rows and a legacy report."""
import argparse
from datetime import datetime, timedelta
import json
import os
from pathlib import Path
import subprocess
from types import SimpleNamespace

from measure_m4_latency import stats
from verify_m4 import HERE, Run, prev, require


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--mysql', required=True, type=Path)
    ap.add_argument('--demo-secrets', required=True, type=Path)
    args = ap.parse_args()
    config = SimpleNamespace(timeout=10, mode='real', expect_model_version=None, period=7,
                             scenario='mixed', model_condition='real')
    check = Run(config)
    pw = json.loads(args.demo_secrets.read_text(encoding='utf-8'))['app']
    require(isinstance(pw, str) and len(pw) >= 32, 'isolated app credential is invalid')
    env = dict(os.environ, MYSQL_PWD=pw)
    cmd = [str(args.mysql), '--no-defaults', '--protocol=TCP', '--host=127.0.0.1', '--port=13306',
           '--user=ftdms_ai_demo', '--default-character-set=utf8mb4', '--batch', '--skip-column-names', 'ftdms_ai_demo']

    def sql(text):
        return subprocess.run(cmd, input=text.encode(), capture_output=True, env=env, check=True, timeout=10).stdout.decode().strip()

    require(sql('SELECT DATABASE();') == 'ftdms_ai_demo', 'not the isolated demo schema')
    owner, uid = check.account('fresh history owner')
    other, _ = check.account('fresh history observer')
    end = datetime.now(prev.SHANGHAI).date()
    start = end - timedelta(days=6)
    require(prev.positive_id(uid), 'fixture owner missing')
    marker = 'm4-history-fixture'
    stats_json = '{"validDays":3}'
    result = {'scenario': 'synthetic persisted history, independent isolated MySQL demo', 'rows': 1000}
    try:
        require(check.call('fresh owner G5', 'GET', '/ai/reports?page=1&size=20', owner)['total'] == 0, 'not a fresh user')
        values = ','.join(f"({uid},'{start}','{end}','{stats_json}','','{marker}','{marker}','DEGRADED','{end} 00:00:01')" for _ in range(999))
        values += f",({uid},'{start}','{end}','{stats_json}','UNVERIFIED OLD MODEL TEXT 50%','{marker}','{marker}','SUCCESS','{end} 00:00:02')"
        sql('INSERT INTO ai_report(user_id,period_start,period_end,summary_json,content,model_name,model_version,status,created_at) VALUES ' + values + ';')
        times = []
        all_ids = []
        for page in range(1, 51):
            data = check.call('G5 page', 'GET', f'/ai/reports?page={page}&size=20', owner)
            times.append(check.evidence['http'][-1]['elapsedSeconds'])
            require(data['total'] == 1000 and len(data['list']) == 20, 'history returned incorrect pagination')
            require(all(item['status'] == 'DEGRADED' and item['validDays'] == 3 and item['periodDays'] == 7 for item in data['list']),
                    'status mapping or persisted fields are wrong')
            all_ids.extend(item['id'] for item in data['list'])
        require(len(set(all_ids)) == 1000 and all_ids == sorted(all_ids, reverse=True), 'same-second sort is unstable')
        old_id = all_ids[0]
        detail = check.call('G6 legacy shows statistics only', 'GET', f'/ai/reports/{old_id}', owner)
        require(detail['status'] == 'DEGRADED' and detail['content'] == ''
                and '仅保留统计摘要' in detail['notice'] and '不展示原有解释' in detail['notice']
                and detail['summaryJson'] == {'validDays': 3}, 'legacy report text leaked or lost its statistics')
        require(check.call('other G5 empty', 'GET', '/ai/reports?page=1&size=20', other)['total'] == 0,
                'other account can see the fixture history')
        check.call('other G6 denied', 'GET', f'/ai/reports/{old_id}', other, code=1004)
        check.call('owner G7 physically deletes old report', 'DELETE', f'/ai/reports/{old_id}', owner)
        require(sql(f"SELECT COUNT(*) FROM ai_report WHERE id={old_id} AND user_id={uid} AND model_version='{marker}';") == '0',
                'G7 did not physically remove the report')
        check.call('owner G6 after delete', 'GET', f'/ai/reports/{old_id}', owner, code=1004)
        result.update(result='PASS', latency=stats(times), strictOrder=True, legacyTextSuppressed=True,
                      legacySummaryRetained=True, ownerOnly=True, physicalDeletion=True)
        require(result['latency']['p95Seconds'] <= 0.4, '1,000-report pagination exceeded local P95 target')
    except (prev.VerificationError, KeyError, subprocess.SubprocessError) as exc:
        result.update(result='FAIL', failure=str(exc) if isinstance(exc, prev.VerificationError) else type(exc).__name__)
    finally:
        try:
            sql(f"DELETE FROM ai_report WHERE user_id={uid} AND model_version='{marker}';")
            result['fixtureRowsCleaned'] = True
        except subprocess.SubprocessError:
            result.update(result='FAIL', fixtureRowsCleaned=False)
        for token in (owner, other):
            check.call('logout', 'POST', '/auth/logout', token)
        (HERE / 'history-1000.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result['result'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
