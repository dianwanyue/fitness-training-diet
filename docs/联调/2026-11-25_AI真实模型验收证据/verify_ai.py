#!/usr/bin/env python3
"""FTDMS G1–G7 HTTP acceptance; run only when the isolated backend is confirmed.

    python -B ai-demo-evidence/verify_ai.py --mode real
    python -B ai-demo-evidence/verify_ai.py --mode degraded

The operator controls the model/backend state. This client talks only to the fixed
loopback backend, never starts/stops services, and never records credentials.
"""

import argparse
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
import http.client
import json
from pathlib import Path
import re
import secrets
import sys
import time


HOST, PORT = "127.0.0.1", 18180
API = "/api/v1"
SCOPE = "BODY_DIET_TRAINING_30D"
SHANGHAI = timezone(timedelta(hours=8))
SECTIONS = ("数据概况", "训练执行", "营养摄入", "体重趋势", "可采取的调整")
HISTORY_FIELDS = ("id", "periodStart", "periodEnd", "periodDays", "status", "validDays", "createdAt")
REPORT_FIELDS = HISTORY_FIELDS + ("content", "modelName", "modelVersion", "notice")
TOKEN_SHAPE = re.compile(r"\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*\b")
MAX_RESPONSE = 1024 * 1024
BASELINE = "d6e983b"


class VerificationError(Exception):
    """Only fixed or validated metadata may appear in an error message."""


def require(condition, message):
    if not condition:
        raise VerificationError(message)


def positive_id(value):
    return type(value) is int and value > 0


def iso_local_timestamp(value):
    if not isinstance(value, str):
        return False
    try:
        return datetime.strptime(value, "%Y-%m-%d %H:%M:%S").isoformat(sep=" ") == value
    except ValueError:
        return False


def compact(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


def utc_now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def round2(value):
    return value.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


class Run:
    def __init__(self, args):
        self.timeout = args.timeout
        self.expected_status = "SUCCESS" if args.mode == "real" else "DEGRADED"
        self.expected_model = args.expect_model_version
        self.period = 7 if args.mode == "real" else 30
        self.secrets = set()
        self.private_labels = set()
        self.step = "startup"
        self.evidence = {
            "schemaVersion": 1,
            "contractCommit": BASELINE,
            "backend": f"http://{HOST}:{PORT}{API}",
            "mode": args.mode,
            "expectedStatus": self.expected_status,
            "modelAvailability": "operator-controlled; inferred at API level from report status, not probed",
            "syntheticAccounts": 2,
            "startedAtUtc": utc_now(),
            "checks": [],
            "http": [],
        }

    def check(self, label, condition, observed=None):
        self.step = label
        row = {"check": label, "pass": bool(condition)}
        if observed is not None:
            row["observed"] = observed
        self.evidence["checks"].append(row)
        require(condition, label)

    def persisted_timestamp(self, label, immediate, persisted):
        valid = iso_local_timestamp(immediate) and iso_local_timestamp(persisted)
        delta = (datetime.fromisoformat(persisted) - datetime.fromisoformat(immediate)).total_seconds() if valid else None
        self.check(label + " timestamps differ by at most one second", valid and abs(delta) <= 1,
                   {"response": immediate, "persisted": persisted, "deltaSeconds": delta,
                    "strictlyEqual": delta == 0} if valid else None)
        if delta:
            self.evidence.setdefault("knownIssues", []).append({"step": label, "issue": "Response and readback are not strictly equal at DATETIME second precision", "deltaSeconds": delta})

    def call(self, label, method, path, token=None, body=None, *, status=200, code=0):
        self.step = label
        row = {"step": label, "method": method, "path": API + path,
               "expectedHttp": status, "expectedCode": code}
        self.evidence["http"].append(row)
        headers = {"Accept": "application/json"}
        payload = None
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        if body is not None:
            headers["Content-Type"] = "application/json; charset=utf-8"
            payload = compact(body).encode("utf-8")
        conn = http.client.HTTPConnection(HOST, PORT, timeout=self.timeout)
        try:
            conn.request(method, API + path, body=payload, headers=headers)
            with conn.getresponse() as resp:
                row["http"] = resp.status
                raw = resp.read(MAX_RESPONSE + 1)
        except (OSError, http.client.HTTPException) as exc:
            raise VerificationError(f"loopback HTTP request failed ({type(exc).__name__})") from None
        finally:
            conn.close()
        require(len(raw) <= MAX_RESPONSE, "response exceeds size limit")
        try:
            envelope = json.loads(raw)
        except (ValueError, UnicodeError):
            raise VerificationError("backend did not return a valid JSON envelope") from None
        require(isinstance(envelope, dict), "backend envelope must be an object")
        observed_code = envelope.get("code")
        row["code"] = observed_code if type(observed_code) is int else None
        require(row["http"] == status and type(observed_code) is int and observed_code == code,
                "HTTP status or application code differs from contract expectation")
        return envelope.get("data")

    def account(self, role, **profile):
        username = "aiv_" + secrets.token_hex(6)
        password = "A9" + secrets.token_hex(12)
        self.private_labels.add(username)
        if profile.get("nickname"):
            self.private_labels.add(profile["nickname"])
        self.secrets.add(password)
        login = {"username": username, "password": password}
        registered = self.call(role + " register", "POST", "/auth/register", body=login | profile)
        require(isinstance(registered, dict) and positive_id(registered.get("id")), "registration missing id")
        logged_in = self.call(role + " login", "POST", "/auth/login", body=login)
        require(isinstance(logged_in, dict) and logged_in.get("tokenType") == "Bearer", "login did not return Bearer token type")
        token = logged_in.get("token")
        require(isinstance(token, str) and bool(token), "login did not return a token")
        self.secrets.add(token)
        self.check(role + " is a fresh ordinary user", registered.get("role") == "USER"
                   and isinstance(logged_in.get("user"), dict)
                   and logged_in["user"].get("id") == registered["id"]
                   and logged_in["user"].get("role") == "USER")
        return token, registered["id"]

    def catalog_id(self, token, path):
        page = self.call("read public seed catalog " + path, "GET", path + "?page=1&size=100", token)
        # CatalogDtos exposes the database flag as Integer (1), not exclusively JSON true.
        item = next((r for r in page["list"] if r.get("isPublic") in (1, True) and positive_id(r.get("id"))), None)
        require(item is not None, "required deployment seed catalog has no visible public items")
        return item["id"]

    def seed(self, token):
        anchor = datetime.now(SHANGHAI).date()
        d4, d3, d2, d1 = ((anchor - timedelta(days=n)).isoformat() for n in (4, 3, 2, 1))
        weights = {d4: 71.4, d3: 70.8, d1: 70.2}
        goal = {"kcal": 2100, "proteinG": 120, "carbG": 240, "fatG": 65}
        self.call("seed nutrition goal", "POST", "/goals", token, goal | {"effectiveDate": d4})
        for index, (day, kg) in enumerate(weights.items(), 1):
            body = self.call(f"seed weight {index}", "PUT", "/body-records", token, {"recordDate": day, "weightKg": kg})
            require(body.get("recordDate") == day and body.get("weightKg") == kg, "weight echo differs from fixture")

        food_id = self.catalog_id(token, "/foods")
        diet_days = {d4: 100, d2: 140}
        snapshots = [self.call(f"seed meal {i}", "POST", "/diets", token,
                               {"recordDate": day, "foodId": food_id, "grams": grams, "meal": "LUNCH"})
                     for i, (day, grams) in enumerate(diet_days.items(), 1)]
        expected_intake = {"validDays": len(diet_days)}
        for nutrient in ("Kcal", "ProteinG", "CarbG", "FatG"):
            values = [Decimal(str(entry["snapshot" + nutrient])) for entry in snapshots]
            expected_intake["avg" + nutrient] = float(round2(sum(values) / len(values)))

        exercise_id = self.catalog_id(token, "/exercises")
        item = {"exerciseId": exercise_id, "targetSets": 1, "targetReps": 8, "targetWeightKg": 20}
        sets = [{"exerciseId": exercise_id, "setNo": 1, "weightKg": 20, "reps": 8}]
        for i, (day, state) in enumerate(((d3, "COMPLETED"), (d1, "CANCELLED")), 1):
            plan = self.call(f"seed training plan {i}", "POST", "/plans", token,
                             {"plannedDate": day, "items": [item]})
            require(positive_id(plan.get("id")), "plan missing id")
            if state == "COMPLETED":
                self.call("seed actual workout linked to plan", "POST", "/workouts", token,
                          {"planId": plan["id"], "performedAt": day + " 12:00:00", "sets": sets})
            path = f"/plans/{plan['id']}/status"
            changed = self.call(f"set training plan {state}", "POST", path, token, {"status": state})
            require(changed.get("status") == state, "plan transition differs from fixture")
        self.call("seed extra workout", "POST", "/workouts", token, {"performedAt": d2 + " 12:00:00", "sets": sets})

        self.evidence["fixture"] = {"bodyWeightKgByDate": weights, "mealGramsByDate": diet_days,
                                    "workoutDates": [d3, d2], "cancelledPlanDate": d1,
                                    "distinctRecordDates": sorted(weights.keys() | diet_days.keys() | {d3, d2})}
        return ({"gender": "UNKNOWN", "heightCm": 175, "weightKg": 70.2}, goal,
                {"plannedCount": 2, "completedCount": 1, "cancelledCount": 1, "completionRate": 1,
                 "workoutCount": 2, "extraWorkoutCount": 1}, expected_intake,
                {"validDays": 3, "first": 71.4, "last": 70.2, "change": -1.2, "sevenDayAvg": 70.8})

    def history(self, token, label, *, total, created=None):
        page = self.call(label, "GET", "/ai/reports?page=1&size=5", token)
        self.check(label + " pagination/count", isinstance(page, dict) and page.get("total") == total
                   and page.get("page") == 1 and page.get("size") == 5 and isinstance(page.get("list"), list)
                   and len(page["list"]) == total)
        if created is not None:
            expected = {key: created[key] for key in HISTORY_FIELDS}
            self.check(label + " row matches report", page["list"] == [expected])
            self.evidence.setdefault("history", {})[label] = {"page": 1, "size": 5, "total": total, "list": [expected]}

    def verify_report(self, report, expected, owner):
        self.check("G4 report fields present", isinstance(report, dict) and all(k in report for k in REPORT_FIELDS))
        known_status = report["status"] if report["status"] in ("SUCCESS", "DEGRADED") else "unexpected"
        self.check("G4 matches requested real/degraded mode", known_status == self.expected_status, known_status)
        fixture_dates = self.evidence["fixture"]["distinctRecordDates"]
        self.check("G4 id/count/period/createdAt", positive_id(report["id"]) and report["periodDays"] == self.period
                   and report["validDays"] == len(fixture_dates) and iso_local_timestamp(report["createdAt"]))
        start, end = (date.fromisoformat(report[k]) for k in ("periodStart", "periodEnd"))
        today = datetime.now(SHANGHAI).date()
        self.check("G4 business-date window includes all fixtures", (end - start).days + 1 == self.period
                   and end in (today, today - timedelta(days=1)) and report["createdAt"][:10] in {end.isoformat(), today.isoformat()}
                   and all(start.isoformat() <= day <= end.isoformat() for day in fixture_dates))
        self.check("G4 modelName/modelVersion/notice are populated", all(isinstance(report[k], str) and report[k].strip()
                   for k in ("modelName", "modelVersion", "notice")))
        if self.expected_model:
            self.check("G4 configured/returned model version matches operator expectation", report["modelVersion"] == self.expected_model)
        content = report["content"]
        if self.expected_status == "SUCCESS":
            self.check("G4 real model returned nonempty content", isinstance(content, str) and bool(content.strip()))
            # The contract retains nonconforming output and warns instead of rewriting it.
            missing = [name for name in SECTIONS if name not in content]
            warning = "请以统计值为准" in report["notice"]
            self.check("G4 missing sections are flagged rather than silently accepted", not missing or warning,
                       {"missingSections": missing, "serverConsistencyWarning": warning})
        else:
            self.check("G4 fallback has empty content and actionable statistics-only notice", content == ""
                       and "模型服务暂不可用" in report["notice"] and "仅保留统计值" in report["notice"])
        self.evidence["report"] = {key: report[key] for key in REPORT_FIELDS}
        path = f"/ai/reports/{report['id']}"
        detail = self.call("G6 owner detail", "GET", path, owner)
        self.check("G6 persisted report fields match G4 except time checked separately", isinstance(detail, dict)
                   and all(k in detail and detail[k] == report[k] for k in REPORT_FIELDS if k != "createdAt"))
        self.persisted_timestamp("G4/G6 report creation", report["createdAt"], detail.get("createdAt"))
        self.evidence["report"]["createdAt"] = detail["createdAt"]
        summary = detail.get("summaryJson")
        profile, goal, training, intake, weight = expected
        notices = summary.get("notices") if isinstance(summary, dict) else None
        anticipated = {"profile": profile, "goal": goal, "training": training, "intake": intake, "weight": weight,
                       "notices": notices} | {k: report[k] for k in ("periodDays", "periodStart", "periodEnd", "validDays")}
        self.check("G6 DS15 exact allowlist and fixture statistics", summary == anticipated and isinstance(notices, list)
                   and bool(notices) and all(isinstance(s, str) and s.strip() for s in notices))
        wire = compact(summary)
        byte_count = len(wire.encode("utf-8"))
        self.check("G6 DS15 size and absence of credentials/synthetic identifiers", 0 < byte_count <= 8192
                   and not TOKEN_SHAPE.search(wire) and not any(secret in wire for secret in self.secrets | self.private_labels),
                   {"compactUtf8Bytes": byte_count, "validDays": report["validDays"]})
        self.evidence["summaryJson"] = summary
        return path, {key: detail[key] for key in REPORT_FIELDS}

    def run(self):
        request = {"periodDays": self.period}
        self.call("anonymous request rejected", "GET", "/ai/consent", status=401, code=1002)
        owner, owner_id = self.account("owner", nickname="AIV-SYNTH-" + secrets.token_hex(4), gender="UNKNOWN", heightCm=175)
        other, other_id = self.account("other")
        self.check("distinct synthetic accounts", owner_id != other_id and owner != other)
        initial = self.call("G1 initial consent", "GET", "/ai/consent", owner)
        self.check("G1 initially ungranted", initial.get("granted") is False and initial.get("scope") == SCOPE
                   and initial.get("grantedAt") is None)
        self.call("G4 generation before consent", "POST", "/ai/reports", owner, request, code=5001)
        self.call("G2 invalid consent scope", "POST", "/ai/consent", owner, {"scope": "ALL_DATA"}, code=1001)
        grant = self.call("G2 grant", "POST", "/ai/consent", owner, {"scope": SCOPE})
        stored_grant = self.call("G1 read back granted consent", "GET", "/ai/consent", owner)
        # Make a fresh timestamp observably different even with DATETIME second precision.
        time.sleep(2.05)
        again = self.call("G2 grant again", "POST", "/ai/consent", owner, {"scope": SCOPE})
        self.check("G2 grants keep the same effective consent and stored grant time", all(
                   r.get("granted") is True and r.get("scope") == SCOPE for r in (grant, stored_grant, again))
                   and again.get("grantedAt") == stored_grant.get("grantedAt")
                   and stored_grant.get("revokedAt") is None)
        self.persisted_timestamp("G2 initial/repeated grants", grant.get("grantedAt"), again.get("grantedAt"))
        self.call("G4 invalid report period", "POST", "/ai/reports", owner, {"periodDays": 15}, code=1001)
        self.call("G4 insufficient data", "POST", "/ai/reports", owner, request, code=5003)
        self.history(owner, "G5 rejected requests leave no history", total=0)
        expected = self.seed(owner)
        # Exercise documented default 30-day interval in the degraded run.
        report = self.call("G4 generate report", "POST", "/ai/reports", owner, request if self.period == 7 else None)
        path, persisted_report = self.verify_report(report, expected, owner)
        self.history(owner, "G5 owner history", total=1, created=persisted_report)
        self.history(other, "G5 other account cannot list owner report", total=0)
        self.call("G6 other account cannot read owner report", "GET", path, other, code=1004)
        self.call("G7 other account cannot delete owner report", "DELETE", path, other, code=1004)
        revoke = self.call("G3 revoke consent", "DELETE", "/ai/consent", owner)
        current = self.call("G1 read consent after revocation", "GET", "/ai/consent", owner)
        self.check("G3 revocation persisted for the same grant", revoke.get("granted") is False
                   and current.get("granted") is False and current.get("grantedAt") == again.get("grantedAt"))
        self.persisted_timestamp("G3 revocation", revoke.get("revokedAt"), current.get("revokedAt"))
        self.call("G3 cannot revoke twice", "DELETE", "/ai/consent", owner, code=5001)
        self.call("G4 cannot generate after revocation even with sufficient data", "POST", "/ai/reports", owner, request, code=5001)
        historical = self.call("G6 owner can still read the existing report after revocation", "GET", path, owner)
        self.check("G6 retained original snapshot after consent revocation", historical.get("summaryJson") == self.evidence["summaryJson"])
        self.history(owner, "G5 history stays unchanged after revocation", total=1, created=persisted_report)
        deletion = self.call("G7 owner deletes report", "DELETE", path, owner)
        self.check("G7 deletion has null data", deletion is None)
        self.call("G6 deleted report is no longer readable", "GET", path, owner, code=1004)
        self.history(owner, "G5 deleted report absent from history", total=0)
        self.call("owner logout", "POST", "/auth/logout", owner)
        self.call("other logout", "POST", "/auth/logout", other)

    def sanitize(self, value):
        if isinstance(value, str):
            for secret in sorted(self.secrets | self.private_labels, key=len, reverse=True):
                value = value.replace(secret, "[REDACTED]")
            return TOKEN_SHAPE.sub("[REDACTED]", value)
        if isinstance(value, list):
            return [self.sanitize(v) for v in value]
        if isinstance(value, dict):
            return {self.sanitize(k): self.sanitize(v) for k, v in value.items()}
        return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mode", choices=("real", "degraded"), required=True)
    parser.add_argument("--timeout", type=int, default=180, help="seconds per loopback HTTP call (default 180)")
    parser.add_argument("--expect-model-version", help="optionally require this exact modelVersion")
    args = parser.parse_args()
    if not 1 <= args.timeout <= 900:
        parser.error("--timeout must be in [1, 900]")
    filename = "api-evidence.json" if args.mode == "real" else "api-degraded.json"
    run = Run(args)
    try:
        run.run()
        run.evidence["result"] = "PASS"
    except VerificationError as exc:
        run.evidence["result"] = "FAIL"
        run.evidence["failure"] = {"step": run.step, "reason": str(exc)}
    except Exception as exc:
        # Exception values from unexpected response shapes may contain private data.
        run.evidence["result"] = "FAIL"
        run.evidence["failure"] = {"step": run.step, "reason": f"unexpected response or local error ({type(exc).__name__})"}
    run.evidence["finishedAtUtc"] = utc_now()
    output = Path(__file__).resolve().with_name(filename)
    evidence = run.sanitize(run.evidence)
    try:
        output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    except (OSError, ValueError, UnicodeError) as exc:
        print(f"Could not write acceptance evidence ({type(exc).__name__})", file=sys.stderr)
        return 2
    print(f"{evidence['result']} {args.mode}: {filename}; {len(evidence['http'])} HTTP calls")
    if evidence["result"] != "PASS":
        failure = evidence["failure"]
        print(f"{failure['step']}: {failure['reason']}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
