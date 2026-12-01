#!/usr/bin/env python3
"""Verify G1–G7 and the actual Chinese report text against independent fixture expectations.

Run only against a local isolated demo. The previous archived script supplies HTTP,
privacy and full G1–G7 journey checks. This script never starts/stops services.
"""
import argparse
import importlib.util
from datetime import date, datetime, timedelta
import json
from pathlib import Path
import re
import sys
import time

HERE = Path(__file__).resolve().parent
prev_spec = importlib.util.spec_from_file_location('prior_demo', HERE.parent / '2026-11-25_AI真实模型验收证据' / 'verify_ai.py')
prev = importlib.util.module_from_spec(prev_spec)
prev_spec.loader.exec_module(prev)
require = prev.require

# Product-facing intended behavior, not read from backend source or computed by the model.
APPROVED = {
    'meals': '可以优先补齐餐次和份量记录；只根据已记录的餐食核对，不把漏记当作零摄入。',
    'training': '可以在训练结束后记录动作、组数与次数，方便区分实际训练和原定计划。',
    'weight': '如希望观察体重趋势，可在相近条件下记录体重，积累更多可比较的记录。',
    'plans': '可以回顾未完成或取消的计划，按可用时间安排便于记录和执行的训练。',
    'keep': '可以继续记录训练、饮食和体重，之后按同一统计口径对比近期记录。',
}


def number(x):
    return f'{x:g}'


def extract_sections(content):
    markers = list(re.finditer(r'【([^】\r\n]+)】', content))
    require(markers and not content[:markers[0].start()].strip(), 'unexpected text before first section')
    require(tuple(match.group(1) for match in markers) == prev.SECTIONS, 'exact five headings in order')
    return {
        item.group(1): content[item.end():markers[i + 1].start() if i + 1 < len(markers) else len(content)].strip()
        for i, item in enumerate(markers)
    }


class Run(prev.Run):
    def __init__(self, args):
        super().__init__(args)
        self.args = args
        self.period = args.period
        self.evidence.update(schemaVersion=2, contractCommit='d6e983b + local M4 closure changes',
                             periodDays=self.period, scenario=args.scenario, modelCondition=args.model_condition,
                             requirement=['FR-24', 'FR-25', 'FR-26', 'FR-27', 'FR-28', 'FR-29'])

    def call(self, *args, **kwargs):
        start = time.perf_counter()
        try:
            return super().call(*args, **kwargs)
        finally:
            self.evidence['http'][-1]['elapsedSeconds'] = round(time.perf_counter() - start, 3)

    def persisted_timestamp(self, label, immediate, persisted):
        valid = prev.iso_local_timestamp(immediate) and immediate == persisted
        self.check(label + ' timestamp exactly matches persisted value', valid,
                   {'response': immediate, 'persisted': persisted})

    def seed(self, token):
        if self.args.scenario == 'sparse':
            time_anchor = datetime.now(prev.SHANGHAI).date()
            dates = [(time_anchor - timedelta(days=d)).isoformat() for d in (6, 3, 1)]
            weights = dict(zip(dates, (71.4, 70.8, 70.2)))
            for day, kg in weights.items():
                self.call('seed weight only', 'PUT', '/body-records', token, {'recordDate': day, 'weightKg': kg})
            eid = self.catalog_id(token, '/exercises')
            plan = self.call('seed solely cancelled plan', 'POST', '/plans', token,
                             {'plannedDate': dates[-1], 'items': [{'exerciseId': eid, 'targetSets': 1, 'targetReps': 8, 'targetWeightKg': 20}]})
            self.call('cancel the only plan', 'POST', f"/plans/{plan['id']}/status", token, {'status': 'CANCELLED'})
            self.evidence['fixture'] = {'bodyWeightKgByDate': weights, 'distinctRecordDates': dates,
                                        'cancelledPlanDate': dates[-1], 'mealGramsByDate': {}, 'workoutDates': []}
            return ({'gender': 'UNKNOWN', 'heightCm': 175, 'weightKg': 70.2}, None,
                    {'plannedCount': 1, 'completedCount': 0, 'cancelledCount': 1, 'workoutCount': 0, 'extraWorkoutCount': 0},
                    {'validDays': 0}, {'validDays': 3, 'first': 71.4, 'last': 70.2, 'change': -1.2, 'sevenDayAvg': 70.8})
        profile, goal, training, intake, weight = super().seed(token)
        old_day = (datetime.now(prev.SHANGHAI).date() - timedelta(days=20)).isoformat()
        self.call('seed boundary weight outside seven days', 'PUT', '/body-records', token,
                  {'recordDate': old_day, 'weightKg': 72.4})
        self.evidence['fixture']['weightOutsideSevenDayWindow'] = {'recordDate': old_day, 'weightKg': 72.4}
        if self.period == 30:
            self.evidence['fixture']['distinctRecordDates'].insert(0, old_day)
            self.evidence['fixture']['bodyWeightKgByDate'][old_day] = 72.4
            weight = dict(weight, first=72.4, validDays=4, change=-2.2)
        return profile, goal, training, intake, weight

    def verify_text(self, report, summary):
        content = report['content']
        self.check('SUCCESS has a nonempty user-facing report without internal envelope', isinstance(content, str)
                   and bool(content.strip()) and 'suggestionId' not in content and 'FTDMS:ADVICE' not in content)
        self.step = 'exact five authoritative sections in order'
        parts = extract_sections(content)
        self.check('exact five authoritative sections in order', list(parts) == list(prev.SECTIONS))
        start, end = summary['periodStart'], summary['periodEnd']
        period, valid = summary['periodDays'], summary['validDays']
        days_in_overview = re.findall(r'\d{4}-\d{2}-\d{2}', parts['数据概况'])
        self.check('overview exact dates and distinct effective-day count', days_in_overview == [start, end]
                   and f'共 {period} 天' in parts['数据概况'] and f'有效记录 {valid} 天' in parts['数据概况']
                   and '去重' in parts['数据概况'], {'dates': days_in_overview, 'validDays': valid})
        train = summary['training']
        training = parts['训练执行']
        label_values = [('计划', train['plannedCount'], '项'), ('完成', train['completedCount'], '项'),
                        ('取消', train['cancelledCount'], '项'), ('实际训练', train['workoutCount'], '次'),
                        ('临时训练', train['extraWorkoutCount'], '次')]
        numbers_match = all(re.findall(fr'{label}\s*(\d+)\s*{unit}', training) == [str(value)]
                            for label, value, unit in label_values)
        rate = re.findall(r'完成率\s*(\d+(?:\.\d+)?)%', training)
        if train.get('completionRate') is None:
            rate_matches = not re.findall(r'\d+(?:\.\d+)?%', training) and '完成率' in training and bool(
                re.search(r'无|不适用|不足|无法', training))
        else:
            rate_matches = rate == [number(train['completionRate'] * 100)] and '未取消计划' in training
        self.check('training exact plan/actual counts and cancellation-adjusted rate; no fabricated percentages',
                   numbers_match and rate_matches, {'ratePercentInText': rate, 'expectedRate': train.get('completionRate')})
        intake = summary['intake']
        nutrition = parts['营养摄入']
        if intake['validDays'] == 0:
            nutrition_ok = '无' in nutrition and '无法' in nutrition and not re.search(r'\d\s*(?:千卡|克)', nutrition)
        else:
            nutrient_values = [('能量', 'avgKcal', '千卡'), ('蛋白质', 'avgProteinG', '克'),
                               ('碳水', 'avgCarbG', '克'), ('脂肪', 'avgFatG', '克')]
            nutrition_ok = (f'饮食有记录 {intake["validDays"]} 天' in nutrition and '不代表全天实际摄入' in nutrition
                            and '缺失日期不补零' in nutrition and '已记录摄入' in nutrition
                            and all(re.findall(fr'{label}\s*(\d+(?:\.\d+)?)\s*{unit}', nutrition)
                                    == [number(intake[field])] for label, field, unit in nutrient_values))
        self.check('nutrition coverage and each nutrient match DS15; no all-day inference or fake zero',
                   nutrition_ok and not re.search(r'严重不足|整体.{0,4}不足|营养缺乏', nutrition),
                   {'intakeDays': intake['validDays'], 'observedKcal': intake.get('avgKcal')})
        weight = summary['weight']
        w_section = parts['体重趋势']
        weight_values = [('首值', 'first'), ('末值', 'last'), ('变化', 'change'), ('平均', 'sevenDayAvg')]
        seven_start = max(date.fromisoformat(start), date.fromisoformat(end) - timedelta(days=6)).isoformat()
        self.check('weight covers exact record days, first/last/change and separate recent-seven-day average',
                   f'体重有记录 {weight["validDays"]} 天' in w_section and f'{seven_start} 至 {end}' in w_section
                   and all(re.findall(fr'{label}\s*([+-]?\d+(?:\.\d+)?)\s*千克', w_section)
                           == [number(weight[field])] for label, field in weight_values),
                   {'recentWeightWindow': [seven_start, end], 'weightDays': weight['validDays']})
        advice = {name for name, text in APPROVED.items() if parts['可采取的调整'] == text}
        eligible = {'keep'}
        if intake['validDays'] < period:
            eligible.add('meals')
        if train['workoutCount'] == 0:
            eligible.add('training')
        if weight['validDays'] < 3 or 'sevenDayAvg' not in weight:
            eligible.add('weight')
        if train['completedCount'] < train['plannedCount']:
            eligible.add('plans')
        self.check('exactly one applicable prewritten safe suggestion and no additional claims',
                   len(advice) == 1 and advice <= eligible, {'selectedTemplate': next(iter(advice), None)})
        self.check('reference-only and non-medical limits in notice', '仅供' in report['notice'] and '不构成医疗' in report['notice'])

    def verify_report(self, report, expected, owner):
        self.check('G4 report contract fields', isinstance(report, dict) and all(k in report for k in prev.REPORT_FIELDS))
        self.evidence['report'] = {key: report[key] for key in prev.REPORT_FIELDS}
        self.check('G4 expected outcome', report['status'] == self.expected_status, report['status'])
        fixture = self.evidence['fixture']['distinctRecordDates']
        start, end = (date.fromisoformat(report[key]) for key in ('periodStart', 'periodEnd'))
        today = datetime.now(prev.SHANGHAI).date()
        self.check('G4 business window, exact covered sample days and local generation time', prev.positive_id(report['id'])
                   and (end - start).days + 1 == self.period == report['periodDays'] and end in (today, today - timedelta(days=1))
                   and len(fixture) == report['validDays'] and all(start.isoformat() <= d <= end.isoformat() for d in fixture)
                   and prev.iso_local_timestamp(report['createdAt']) and report['createdAt'][:10] == today.isoformat())
        if self.expected_model:
            self.check('configured exact Qwen model tag in real G4', report['modelVersion'] == self.expected_model)
        if self.expected_status == 'DEGRADED':
            self.check('DEGRADED exposes empty content and only the statistics', report['content'] == ''
                       and '仅保留统计值' in report['notice'] and '重试' in report['notice'])
        report_id = report['id']
        path = f'/ai/reports/{report_id}'
        detail = self.call('G6 owner detail', 'GET', path, owner)
        self.check('G6 restores exact G4 response fields', all(detail.get(key) == report[key] for key in prev.REPORT_FIELDS))
        self.persisted_timestamp('G4/G6 report creation', report['createdAt'], detail['createdAt'])
        summary = detail['summaryJson']
        self.evidence['summaryJson'] = summary
        profile, goal, training, intake, weight = expected
        notices = summary.get('notices')
        anticipated = {'profile': profile, 'training': training, 'intake': intake, 'weight': weight,
                       'notices': notices} | {k: report[k] for k in ('periodDays', 'periodStart', 'periodEnd', 'validDays')}
        if goal is not None:
            anticipated['goal'] = goal
        self.check('G6 DS15 exact shape and values independently derived from synthetic fixtures',
                   summary == anticipated and isinstance(notices, list) and len(notices) >= 2)
        wire = prev.compact(summary)
        self.check('G6 bounded summary with no credentials or identifiers', len(wire.encode('utf-8')) <= 8192
                   and not prev.TOKEN_SHAPE.search(wire) and not any(secret in wire for secret in self.secrets | self.private_labels))
        if self.expected_status == 'SUCCESS':
            self.verify_text(report, summary)
        measurement = next(row['elapsedSeconds'] for row in self.evidence['http'] if row['step'] == 'G4 generate report')
        self.check('G4 fits requested demo response ceiling in seconds', measurement <= (65 if self.args.mode == 'degraded' else 60), measurement)
        return path, {key: detail[key] for key in prev.REPORT_FIELDS}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mode', choices=('real', 'degraded'), required=True)
    parser.add_argument('--scenario', choices=('mixed', 'sparse'), default='mixed')
    parser.add_argument('--period', type=int, choices=(7, 30), required=True)
    parser.add_argument('--port', type=int, choices=(18180, 18181), default=18180)
    parser.add_argument('--model-condition', choices=('real', 'unreachable', 'timeout', 'invalid-response'), default='real')
    parser.add_argument('--expect-model-version', default='qwen3:4b-instruct-2507-q4_K_M')
    parser.add_argument('--timeout', type=int, default=100)
    args = parser.parse_args()
    if (args.mode == 'real') != (args.model_condition == 'real'):
        parser.error('--mode and --model-condition must describe the same scenario')
    if args.mode == 'degraded':
        args.expect_model_version = None
    prev.PORT = args.port
    run = Run(args)
    try:
        run.run()
        run.evidence['result'] = 'PASS'
    except prev.VerificationError as exc:
        run.evidence['result'] = 'FAIL'
        run.evidence['failure'] = {'step': run.step, 'reason': str(exc)}
    except Exception as exc:
        run.evidence['result'] = 'FAIL'
        run.evidence['failure'] = {'step': run.step, 'reason': f'unexpected shape or runtime error ({type(exc).__name__})'}
    run.evidence['finishedAtUtc'] = prev.utc_now()
    result = run.sanitize(run.evidence)
    if result['result'] != 'PASS':
        print(result['failure'], file=sys.stderr)
    out = HERE / f'{args.model_condition}-{args.period}-{args.scenario}.json'
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False) + '\n', encoding='utf-8')
    print(f'{result["result"]} {out.name}: {len(result["http"])} HTTP calls, {len(result["checks"])} checks')
    return 0 if result['result'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
