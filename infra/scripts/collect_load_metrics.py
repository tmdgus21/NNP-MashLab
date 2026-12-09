"""Collect Potato Meet load-test ranges from the internal Prometheus.

Reads the PromQL already used by infra/grafana/dashboards/potato-meet-monitoring.json.
Does not change Grafana, Prometheus, the database, or any service. Missing samples
stay blank. A numeric 0 returned by Prometheus, including the dashboard 5xx rate
when requests exist and no 5xx series exists, is kept as 0.

CPU panels keep the dashboard's [5m] rate and add the same expression with [1m].
"""

from __future__ import annotations

import csv
import json
import math
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

KST = timezone(timedelta(hours=9))
DAY = (2026, 11, 30)
STEP = 15
STEP_TEXT = "15s"
INTERNAL_HOSTS = frozenset({"prometheus", "127.0.0.1", "localhost"})

# JMeter results.jtl: first sample time through last sample time plus elapsed. KST.
WINDOWS = (
    ("api-1", "API 1명", "02:26:44", "02:27:45", "api-1-20261130-022642"),
    ("ai-meetings-1", "AI 모임 1개", "04:20:54", "04:24:22", "ai-1-20261130-042053"),
    ("api-10-fail", "API 10명 실패", "05:25:36", "05:25:39", "api-10-20261130-052534"),
    ("api-10-ok", "API 10명 성공", "06:50:51", "06:51:54", "api-10-20261130-065049"),
    ("api-30", "API 30명", "06:52:31", "06:53:39", "api-30-20261130-065229"),
    ("api-50", "API 50명", "06:54:47", "06:56:06", "api-50-20261130-065445"),
    ("ai-meetings-3", "AI 모임 3개", "06:57:04", "07:01:39", "ai-3-20261130-065703"),
    ("ai-meetings-5", "AI 모임 5개", "10:32:12", "10:36:47", "ai-5-20261130-103210"),
)

HOST_CPU_5M = '100 * (1 - avg(rate(node_cpu_seconds_total{mode="idle"}[5m])))'
CONTAINER_CPU_5M = (
    '100 * sum by (name) (rate(container_cpu_usage_seconds_total{job="cadvisor",name=~".+",name!="/",name!~".+[.](slice|scope)"}[5m]))\n'
    '/ scalar(count(node_cpu_seconds_total{job="node-exporter",mode="idle"}))'
)
QWEN_CPU_5M = (
    "100 * (\n"
    'sum(rate(container_cpu_usage_seconds_total{job="cadvisor",id=~"/system[.]slice/conditional-ok-qwen[.]service"}[5m]))\n'
    "or\n"
    'sum(rate(container_cpu_usage_seconds_total{job="cadvisor",name="conditional-ok-qwen.service"}[5m]))\n'
    ')\n/ scalar(count(node_cpu_seconds_total{job="node-exporter",mode="idle"}))'
)
QWEN_CORES_5M = (
    'sum(rate(container_cpu_usage_seconds_total{job="cadvisor",id=~"/system[.]slice/conditional-ok-qwen[.]service"}[5m]))\n'
    "or\n"
    'sum(rate(container_cpu_usage_seconds_total{job="cadvisor",name="conditional-ok-qwen.service"}[5m]))'
)

QUERIES = (
    ("host_cpu_5m", "호스트 CPU (5분)", HOST_CPU_5M, "percent"),
    ("host_cpu_1m", "호스트 CPU (1분)", HOST_CPU_5M.replace("[5m]", "[1m]"), "percent"),
    (
        "host_ram",
        "호스트 RAM",
        "100 * (1 - node_memory_MemAvailable_bytes / node_memory_MemTotal_bytes)",
        "percent",
    ),
    (
        "disk",
        "서버 디스크",
        "100 * (\n"
        '  1 - node_filesystem_avail_bytes{job="node-exporter",fstype!~"tmpfs|devtmpfs|overlay|squashfs|ramfs|aufs"}\n'
        '  / node_filesystem_size_bytes{job="node-exporter",fstype!~"tmpfs|devtmpfs|overlay|squashfs|ramfs|aufs"}\n'
        ")",
        "percent",
    ),
    ("pg_up", "PostgreSQL Exporter 연결 상태", "pg_up", "short"),
    (
        "pg_deadlocks",
        "PostgreSQL 데드락 누적 횟수",
        "pg_stat_database_deadlocks",
        "counter",
    ),
    ("rps", "FastAPI 초당 요청 수", "sum(rate(http_requests_total[5m]))", "reqps"),
    (
        "latency_avg_ms",
        "FastAPI 평균 응답시간 (ms)",
        "1000 * sum(rate(http_request_duration_seconds_sum[5m])) / sum(rate(http_request_duration_seconds_count[5m]))",
        "ms",
    ),
    (
        "p95_highr_ms",
        "FastAPI P95 전체 (SSE 포함)",
        "1000 * histogram_quantile(0.95, sum by (le) (rate(http_request_duration_highr_seconds_bucket[5m])))",
        "ms",
    ),
    (
        "p95_no_sse_ms",
        "FastAPI P95 SSE 제외",
        '1000 * histogram_quantile(0.95, sum by (le) (rate(http_request_duration_seconds_bucket{handler!="/v1/meetings/{room_id}/events"}[5m])))',
        "ms",
    ),
    (
        "p99_highr_ms",
        "FastAPI P99 전체 (SSE 포함)",
        "1000 * histogram_quantile(0.99, sum by (le) (rate(http_request_duration_highr_seconds_bucket[5m])))",
        "ms",
    ),
    (
        "p99_no_sse_ms",
        "FastAPI P99 SSE 제외",
        '1000 * histogram_quantile(0.99, sum by (le) (rate(http_request_duration_seconds_bucket{handler!="/v1/meetings/{room_id}/events"}[5m])))',
        "ms",
    ),
    (
        "error_rate_5xx",
        "FastAPI 5xx 오류율",
        "100 * (\n"
        '  sum(rate(http_requests_total{status="5xx"}[5m]))\n'
        "  or\n"
        "  (sum(rate(http_requests_total[5m])) * 0)\n"
        ")\n/ sum(rate(http_requests_total[5m]))",
        "percent",
    ),
    (
        "rps_5xx",
        "FastAPI 5xx 건수",
        'sum(rate(http_requests_total{status="5xx"}[5m]))',
        "reqps",
    ),
    (
        "rps_4xx",
        "FastAPI 4xx 건수",
        'sum(rate(http_requests_total{status="4xx"}[5m]))',
        "reqps",
    ),
    ("pg_backends", "PostgreSQL 전체 연결 수", "sum(pg_stat_database_numbackends)", "short"),
    (
        "pg_backends_app",
        "PostgreSQL 앱 DB 연결 수",
        'sum(pg_stat_database_numbackends{datname="potato_server_v2"})',
        "short",
    ),
    (
        "pg_active",
        "PostgreSQL Active 연결 수",
        'sum(pg_stat_activity_count{datname="potato_server_v2",state="active"})',
        "short",
    ),
    (
        "pg_conn_pct",
        "PostgreSQL 최대 연결 대비 사용률",
        "100 * sum(pg_stat_database_numbackends)\n/ sum(pg_settings_max_connections)",
        "percent",
    ),
    ("container_cpu_5m", "컨테이너 CPU (5분, 호스트 대비)", CONTAINER_CPU_5M, "percent"),
    (
        "container_cpu_1m",
        "컨테이너 CPU (1분, 호스트 대비)",
        CONTAINER_CPU_5M.replace("[5m]", "[1m]"),
        "percent",
    ),
    (
        "container_ram",
        "컨테이너 RAM (호스트 대비)",
        '100 * sum by (name) (container_memory_working_set_bytes{job="cadvisor",name=~".+",name!="/",name!~".+[.](slice|scope)"})\n'
        '/ scalar(sum(node_memory_MemTotal_bytes{job="node-exporter"}))',
        "percent",
    ),
    ("qwen_cpu_5m", "Qwen CPU (5분, 호스트 대비)", QWEN_CPU_5M, "percent"),
    ("qwen_cpu_1m", "Qwen CPU (1분, 호스트 대비)", QWEN_CPU_5M.replace("[5m]", "[1m]"), "percent"),
    (
        "qwen_ram_gib",
        "Qwen RAM (GiB)",
        "(\n"
        'sum(container_memory_working_set_bytes{job="cadvisor",id=~"/system[.]slice/conditional-ok-qwen[.]service"})\n'
        "or\n"
        'sum(container_memory_working_set_bytes{job="cadvisor",name="conditional-ok-qwen.service"})\n'
        ") / 1024 / 1024 / 1024",
        "gib",
    ),
    ("qwen_cores_5m", "Qwen CPU 코어 (5분)", QWEN_CORES_5M, "cores"),
    ("qwen_cores_1m", "Qwen CPU 코어 (1분)", QWEN_CORES_5M.replace("[5m]", "[1m]"), "cores"),
)


def kst_clock(hms: str) -> datetime:
    parts = [int(part) for part in hms.split(":")]
    while len(parts) < 3:
        parts.append(0)
    hour, minute, second = parts
    return datetime(*DAY, hour, minute, second, tzinfo=KST)


def assert_internal(base_url: str) -> str:
    parsed = urllib.parse.urlparse(base_url)
    host = (parsed.hostname or "").lower()
    if parsed.scheme != "http" or host not in INTERNAL_HOSTS:
        raise SystemExit(
            "Prometheus URL must be http://prometheus, http://127.0.0.1, or http://localhost"
        )
    return base_url.rstrip("/")


def grid(start_unix: int, end_unix: int, step: int, aligned: bool) -> list[int]:
    start = start_unix
    if aligned and start % step:
        start += step - (start % step)
    times = []
    stamp = start
    while stamp <= end_unix:
        times.append(stamp)
        stamp += step
    return times


def choose_grid(start_unix: int, end_unix: int, observed: set[int]) -> list[int]:
    plain = grid(start_unix, end_unix, STEP, aligned=False)
    aligned = grid(start_unix, end_unix, STEP, aligned=True)
    plain_hits = sum(1 for stamp in observed if stamp in set(plain))
    aligned_hits = sum(1 for stamp in observed if stamp in set(aligned))
    if observed and aligned_hits > plain_hits:
        return aligned
    return plain


def series_label(metric: dict) -> str:
    return ",".join(
        f"{key}={metric[key]}"
        for key in sorted(metric)
        if key not in {"__name__", "le"}
    )


def parse_sample(raw: str) -> float | None:
    if raw in {"NaN", "+Inf", "-Inf", "Inf"}:
        return None
    try:
        value = float(raw)
    except ValueError:
        return None
    if math.isnan(value) or math.isinf(value):
        return None
    return value


def format_stat(value: float | None) -> str:
    if value is None:
        return ""
    text = f"{value:.6f}".rstrip("0").rstrip(".")
    return text or "0"


def points_by_series(payload: dict) -> dict[str, dict[int, str]]:
    grouped: dict[str, dict[int, str]] = {}
    data = payload.get("data") or {}
    for series in data.get("result") or []:
        label = series_label(series.get("metric") or {})
        bucket = grouped.setdefault(label, {})
        for stamp, raw in series.get("values") or []:
            bucket[int(round(float(stamp)))] = str(raw)
    return grouped


def summarize_series(samples: list[float]) -> tuple[str, str, str]:
    if not samples:
        return "", "", ""
    return (
        format_stat(sum(samples) / len(samples)),
        format_stat(max(samples)),
        format_stat(min(samples)),
    )


def query_range(base_url: str, expr: str, start: datetime, end: datetime, timeout: float) -> tuple[dict, str]:
    params = urllib.parse.urlencode(
        {
            "query": expr,
            "start": start.isoformat(),
            "end": end.isoformat(),
            "step": STEP_TEXT,
        }
    )
    request = urllib.request.Request(
        f"{base_url}/api/v1/query_range?{params}",
        headers={"User-Agent": "potato-meet-load-metrics"},
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            body = response.read().decode("utf-8")
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        return {"status": "error", "error": detail or str(exc)}, detail
    except urllib.error.URLError as exc:
        return {"status": "error", "error": str(exc.reason)}, str(exc.reason)
    try:
        return json.loads(body), body
    except json.JSONDecodeError:
        return {"status": "error", "error": "response was not JSON"}, body


def collect_metric(payload: dict, start: datetime, end: datetime) -> tuple[list[dict], dict]:
    start_unix = int(start.timestamp())
    end_unix = int(end.timestamp())
    grouped = points_by_series(payload) if payload.get("status") == "success" else {}
    observed = {stamp for bucket in grouped.values() for stamp in bucket}
    expected = choose_grid(start_unix, end_unix, observed)
    expected_set = set(expected)
    rows = []
    stats = []
    labels = list(grouped) or [""]
    for label in labels:
        bucket = grouped.get(label, {})
        samples = []
        missing = 0
        for stamp in expected:
            raw = bucket.get(stamp)
            value = parse_sample(raw) if raw is not None else None
            if value is None:
                missing += 1
                rows.append(
                    {
                        "series": label,
                        "timestamp_unix": stamp,
                        "value": "",
                        "status": "missing",
                    }
                )
                continue
            samples.append(value)
            rows.append(
                {
                    "series": label,
                    "timestamp_unix": stamp,
                    "value": raw,
                    "status": "ok",
                }
            )
        for stamp, raw in sorted(bucket.items()):
            if stamp in expected_set:
                continue
            value = parse_sample(raw)
            if value is None:
                rows.append(
                    {
                        "series": label,
                        "timestamp_unix": stamp,
                        "value": "",
                        "status": "missing",
                    }
                )
                continue
            samples.append(value)
            rows.append(
                {
                    "series": label,
                    "timestamp_unix": stamp,
                    "value": raw,
                    "status": "ok",
                }
            )
        avg, high, low = summarize_series(samples)
        off_grid = sum(
            1
            for stamp, raw in bucket.items()
            if stamp not in expected_set and parse_sample(raw) is not None
        )
        note = "samples fell outside the 15s grid" if off_grid and missing == len(expected) else ""
        stats.append(
            {
                "series": label,
                "sample_count": len(samples),
                "missing_count": missing,
                "avg": avg,
                "max": high,
                "min": low,
                "note": note,
            }
        )
    return rows, stats


def write_csv(path: Path, header: list[str], rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=header, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(rows)


def coverage(sample_count: int, missing_count: int) -> str:
    if sample_count == 0:
        return "absent"
    if missing_count == 0:
        return "complete"
    return "partial"


def counter_delta(values: list[float]) -> tuple[str, str]:
    if len(values) < 2:
        return "", "fewer than 2 samples"
    delta = values[-1] - values[0]
    if delta < 0:
        return "", "counter reset"
    return format_stat(delta), ""


def classify_line(line: str) -> list[str]:
    lowered = line.lower()
    found = []
    if "ai_summary skipped busy" in lowered or "qwenbusy" in lowered:
        found.extend(["busy", "skip"])
    if any(token in line for token in ("QwenTimeout", "TimeoutError", "timed out")):
        found.append("timeout")
    if "ai_summary_ready" in lowered or (
        "/v1/chat/completions" in lowered and (" 200" in line or "status=200" in lowered)
    ):
        found.append("success")
    if "slot" in lowered and "release" in lowered and "stop processing" in lowered:
        found.append("success")
    return found


def parse_log_time(line: str) -> datetime | None:
    token = line.split(" ", 1)[0]
    if token.endswith("Z"):
        token = token[:-1] + "+00:00"
    if len(token) >= 5 and token[-5] in "+-" and token[-3] != ":":
        token = token[:-2] + ":" + token[-2:]
    try:
        parsed = datetime.fromisoformat(token)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=KST)
    return parsed.astimezone(KST)


def window_for(moment: datetime) -> tuple[str, str] | None:
    for window_id, label, start_hm, end_hm, _jmeter in WINDOWS:
        if kst_clock(start_hm) <= moment <= kst_clock(end_hm):
            return window_id, label
    return None


def run_command(args: list[str]) -> tuple[str, str]:
    try:
        completed = subprocess.run(args, check=False, capture_output=True, text=True, timeout=120)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return "", str(exc)
    if completed.returncode != 0:
        detail = (completed.stderr or completed.stdout or "").strip()
        return "", detail or f"exit {completed.returncode}"
    output = completed.stdout or ""
    if completed.stderr:
        output = output + ("" if output.endswith("\n") or not output else "\n") + completed.stderr
    return output, ""


def collect_service_logs(out_dir: Path) -> None:
    start = min(kst_clock(item[2]) for item in WINDOWS)
    end = max(kst_clock(item[3]) for item in WINDOWS) + timedelta(seconds=1)
    since = start.strftime("%Y-%m-%d %H:%M:%S")
    until = end.strftime("%Y-%m-%d %H:%M:%S")
    sources = (
        (
            "qwen",
            ["journalctl", "-u", "conditional-ok-qwen.service", "--since", since, "--until", until, "--no-pager", "-o", "short-iso"],
        ),
        (
            "api",
            ["docker", "logs", "-t", "--since", start.isoformat(), "--until", end.isoformat(), "backend-api"],
        ),
    )
    events = []
    notes = []
    ok_sources = []
    for source, command in sources:
        text, error = run_command(command)
        if error:
            notes.append(f"{source}: {error}")
            continue
        ok_sources.append(source)
        for raw in text.splitlines():
            moment = parse_log_time(raw)
            if moment is None:
                continue
            matched = window_for(moment)
            if matched is None:
                continue
            categories = classify_line(raw)
            if not categories:
                if any(token in raw.lower() for token in ("ai_summary", "chat/completions", "qwen")):
                    categories = ["unmatched"]
                else:
                    continue
            for category in categories:
                events.append(
                    {
                        "window_id": matched[0],
                        "window_label": matched[1],
                        "source": source,
                        "timestamp_kst": moment.isoformat(),
                        "category": category,
                        "line": category,
                    }
                )
    write_csv(
        out_dir / "qwen-events.csv",
        ["window_id", "window_label", "source", "timestamp_kst", "category", "line"],
        events,
    )
    summary = []
    for window_id, label, _start_hm, _end_hm, jmeter_result in WINDOWS:
        counts = {name: 0 for name in ("success", "busy", "skip", "timeout", "unmatched")}
        for event in events:
            if event["window_id"] == window_id and event["category"] in counts:
                counts[event["category"]] += 1
        note = " | ".join(notes)
        collected = bool(ok_sources)
        summary.append(
            {
                "window_id": window_id,
                "window_label": label,
                "jmeter_result": jmeter_result,
                "success": counts["success"] if collected else "",
                "busy": counts["busy"] if collected else "",
                "skip": counts["skip"] if collected else "",
                "timeout": counts["timeout"] if collected else "",
                "unmatched": counts["unmatched"] if collected else "",
                "note": note,
            }
        )
    write_csv(
        out_dir / "qwen-summary.csv",
        ["window_id", "window_label", "jmeter_result", "success", "busy", "skip", "timeout", "unmatched", "note"],
        summary,
    )


def write_gap_reports(out_dir: Path, summary_rows: list[dict], timeseries_rows: list[dict]) -> None:
    gaps = []
    for row in summary_rows:
        if row["missing_count"] == "":
            state = "error"
            missing_count = ""
            sample_count = row["sample_count"]
        else:
            sample_count = int(row["sample_count"])
            missing_count = int(row["missing_count"])
            state = coverage(sample_count, missing_count)
        gaps.append(
            {
                "window_id": row["window_id"],
                "window_label": row["window_label"],
                "metric_id": row["metric_id"],
                "series": row["series"],
                "sample_count": sample_count,
                "missing_count": missing_count,
                "coverage": state,
                "note": row["note"],
            }
        )
    write_csv(
        out_dir / "missing.csv",
        ["window_id", "window_label", "metric_id", "series", "sample_count", "missing_count", "coverage", "note"],
        gaps,
    )
    rollup = []
    for window_id, label, start_hm, end_hm, jmeter_result in WINDOWS:
        rows = [row for row in gaps if row["window_id"] == window_id]
        rollup.append(
            {
                "window_id": window_id,
                "window_label": label,
                "jmeter_result": jmeter_result,
                "start_kst": kst_clock(start_hm).isoformat(),
                "end_kst": kst_clock(end_hm).isoformat(),
                "series_rows": len(rows),
                "complete": sum(1 for row in rows if row["coverage"] == "complete"),
                "partial": sum(1 for row in rows if row["coverage"] == "partial"),
                "absent": sum(1 for row in rows if row["coverage"] == "absent"),
                "error": sum(1 for row in rows if row["coverage"] == "error"),
            }
        )
    write_csv(
        out_dir / "missing-by-window.csv",
        ["window_id", "window_label", "jmeter_result", "start_kst", "end_kst", "series_rows", "complete", "partial", "absent", "error"],
        rollup,
    )
    grouped: dict[tuple[str, str], list[tuple[int, float]]] = {}
    for row in timeseries_rows:
        if row["metric_id"] != "pg_deadlocks" or row["status"] != "ok":
            continue
        value = parse_sample(row["value"])
        if value is None:
            continue
        grouped.setdefault((row["window_id"], row["series"]), []).append((int(row["timestamp_unix"]), value))
    deadlock_rows = []
    seen = set()
    for row in summary_rows:
        if row["metric_id"] != "pg_deadlocks":
            continue
        key = (row["window_id"], row["series"])
        if key in seen:
            continue
        seen.add(key)
        samples = [value for _stamp, value in sorted(grouped.get(key, []))]
        delta, note = counter_delta(samples)
        if row["note"]:
            note = row["note"] if not note else f"{row['note']}; {note}"
        deadlock_rows.append(
            {
                "window_id": row["window_id"],
                "window_label": row["window_label"],
                "series": row["series"],
                "sample_count": row["sample_count"],
                "missing_count": row["missing_count"],
                "first": format_stat(samples[0]) if samples else "",
                "last": format_stat(samples[-1]) if samples else "",
                "increase": delta,
                "note": note,
            }
        )
    write_csv(
        out_dir / "deadlocks.csv",
        ["window_id", "window_label", "series", "sample_count", "missing_count", "first", "last", "increase", "note"],
        deadlock_rows,
    )


def grant_host_read(root: Path) -> None:
    paths = [root, *list(root.rglob("*"))]
    for path in paths:
        if path.name == "access.csv":
            continue
        try:
            path.chmod(0o700 if path.is_dir() else 0o600)
        except OSError:
            pass
    rows = []
    for path in [root, *root.rglob("*")]:
        if path.name == "access.csv":
            continue
        mode = path.stat().st_mode
        rows.append(
            {
                "path": "." if path == root else str(path.relative_to(root)),
                "type": "dir" if path.is_dir() else "file",
                "mode": oct(mode & 0o777),
                "uid": path.stat().st_uid,
                "gid": path.stat().st_gid,
            }
        )
    write_csv(root / "access.csv", ["path", "type", "mode", "uid", "gid"], rows)
    try:
        (root / "access.csv").chmod(0o600)
    except OSError:
        pass


def write_windows(out_dir: Path) -> None:
    write_csv(
        out_dir / "windows.csv",
        ["window_id", "window_label", "jmeter_result", "start_kst", "end_kst"],
        [
            {
                "window_id": window_id,
                "window_label": label,
                "jmeter_result": jmeter_result,
                "start_kst": kst_clock(start_hm).isoformat(),
                "end_kst": kst_clock(end_hm).isoformat(),
            }
            for window_id, label, start_hm, end_hm, jmeter_result in WINDOWS
        ],
    )


def run(base_url: str, out_dir: Path, timeout: float, *, metrics: bool, logs: bool) -> int:
    if metrics:
        base_url = assert_internal(base_url)
    out_dir.mkdir(parents=True, exist_ok=True)
    write_windows(out_dir)
    timeseries_rows = []
    summary_rows = []
    failures = 0
    if not metrics:
        if logs:
            collect_service_logs(out_dir)
        grant_host_read(out_dir)
        return 0
    for window_id, label, start_hm, end_hm, jmeter_result in WINDOWS:
        start = kst_clock(start_hm)
        end = kst_clock(end_hm)
        raw_dir = out_dir / "raw" / window_id
        raw_dir.mkdir(parents=True, exist_ok=True)
        for metric_id, title, expr, unit in QUERIES:
            payload, body = query_range(base_url, expr, start, end, timeout)
            document = {
                "window_id": window_id,
                "metric_id": metric_id,
                "expr": expr,
                "start": start.isoformat(),
                "end": end.isoformat(),
                "step": STEP_TEXT,
                "body": payload,
            }
            (raw_dir / f"{metric_id}.json").write_text(
                json.dumps(document, ensure_ascii=False, indent=2) + "\n",
                encoding="utf-8",
            )
            if payload.get("status") != "success":
                failures += 1
                summary_rows.append(
                    {
                        "window_id": window_id,
                        "window_label": label,
                        "jmeter_result": jmeter_result,
                        "start_kst": start.isoformat(),
                        "end_kst": end.isoformat(),
                        "metric_id": metric_id,
                        "metric_title": title,
                        "series": "",
                        "sample_count": 0,
                        "missing_count": "",
                        "avg": "",
                        "max": "",
                        "min": "",
                        "unit": unit,
                        "note": str(payload.get("error") or body or "query failed"),
                    }
                )
                continue
            rows, stats = collect_metric(payload, start, end)
            for row in rows:
                stamp = datetime.fromtimestamp(row["timestamp_unix"], KST)
                timeseries_rows.append(
                    {
                        "window_id": window_id,
                        "window_label": label,
                        "metric_id": metric_id,
                        "metric_title": title,
                        "series": row["series"],
                        "timestamp_unix": row["timestamp_unix"],
                        "timestamp_kst": stamp.isoformat(),
                        "value": row["value"],
                        "status": row["status"],
                    }
                )
            for stat in stats:
                summary_rows.append(
                    {
                        "window_id": window_id,
                        "window_label": label,
                        "jmeter_result": jmeter_result,
                        "start_kst": start.isoformat(),
                        "end_kst": end.isoformat(),
                        "metric_id": metric_id,
                        "metric_title": title,
                        "series": stat["series"],
                        "sample_count": stat["sample_count"],
                        "missing_count": stat["missing_count"],
                        "avg": stat["avg"],
                        "max": stat["max"],
                        "min": stat["min"],
                        "unit": unit,
                        "note": stat["note"],
                    }
                )
        print(f"{window_id} {label} {start_hm}-{end_hm}", file=sys.stderr)
    write_csv(
        out_dir / "timeseries.csv",
        [
            "window_id",
            "window_label",
            "metric_id",
            "metric_title",
            "series",
            "timestamp_unix",
            "timestamp_kst",
            "value",
            "status",
        ],
        timeseries_rows,
    )
    write_csv(
        out_dir / "summary.csv",
        [
            "window_id",
            "window_label",
            "jmeter_result",
            "start_kst",
            "end_kst",
            "metric_id",
            "metric_title",
            "series",
            "sample_count",
            "missing_count",
            "avg",
            "max",
            "min",
            "unit",
            "note",
        ],
        summary_rows,
    )
    write_gap_reports(out_dir, summary_rows, timeseries_rows)
    if logs:
        collect_service_logs(out_dir)
    grant_host_read(out_dir)
    print(f"wrote {out_dir / 'timeseries.csv'}", file=sys.stderr)
    print(f"wrote {out_dir / 'summary.csv'}", file=sys.stderr)
    return 1 if failures else 0


def self_check() -> None:
    cpu_1m = [item for item in QUERIES if item[0].endswith("_1m")]
    cpu_5m = [item for item in QUERIES if item[0].endswith("_5m")]
    if len(cpu_1m) != 4 or len(cpu_5m) != 4:
        raise SystemExit("CPU 1m and 5m queries must stay paired")
    for metric_id, _title, expr, _unit in cpu_1m:
        if "[5m]" in expr or "[1m]" not in expr:
            raise SystemExit(f"{metric_id} is not a 1m query")
    for metric_id, _title, expr, _unit in cpu_5m:
        if "[1m]" in expr or "[5m]" not in expr:
            raise SystemExit(f"{metric_id} is not a 5m query")
    start = kst_clock("02:26")
    end = kst_clock("02:28")
    payload = {
        "status": "success",
        "data": {
            "resultType": "matrix",
            "result": [
                {
                    "metric": {},
                    "values": [
                        [int(start.timestamp()), "1"],
                        [int(start.timestamp()) + STEP, "NaN"],
                        [int(start.timestamp()) + (3 * STEP), "0"],
                    ],
                }
            ],
        },
    }
    rows, _meta = collect_metric(payload, start, end)
    missing = [row for row in rows if row["status"] == "missing"]
    zeros = [row for row in rows if row["value"] == "0"]
    if not missing or any(row["value"] == "0" for row in missing):
        raise SystemExit("missing samples were stored as 0")
    if len(zeros) != 1:
        raise SystemExit("a real 0 sample was dropped")
    samples = [parse_sample(row["value"]) for row in rows if row["status"] == "ok"]
    avg, high, low = summarize_series([value for value in samples if value is not None])
    if avg in {"", "0"} or low != "0" or high != "1":
        raise SystemExit(f"summary mixed missing data into stats: {avg} {high} {low}")
    empty_rows, _meta = collect_metric(
        {"status": "success", "data": {"resultType": "matrix", "result": []}},
        start,
        end,
    )
    if not empty_rows or any(row["value"] for row in empty_rows):
        raise SystemExit("an empty range was filled with a value")
    if not any(item[0] == "pg_deadlocks" and item[2] == "pg_stat_database_deadlocks" for item in QUERIES):
        raise SystemExit("deadlock counter query missing")
    single, single_note = counter_delta([1.0])
    flat, _flat_note = counter_delta([2.0, 2.0])
    rose, _rose_note = counter_delta([2.0, 5.0])
    if single != "" or not single_note or flat != "0" or rose != "3":
        raise SystemExit("deadlock increase treated a short counter as zero")
    if classify_line("ai_summary skipped busy run_id=abc") != ["busy", "skip"]:
        raise SystemExit("busy skip line was not classified")
    if "timeout" not in classify_line("QwenTimeout"):
        raise SystemExit("timeout line was not classified")
    if "success" not in classify_line("POST /v1/chat/completions 200"):
        raise SystemExit("success line was not classified")
    if "success" not in classify_line("slot release: id 0 | stop processing: n_tokens = 1"):
        raise SystemExit("qwen completion line was not classified")
    moment = parse_log_time("2026-11-30T05:25:37+09:00 backend-api message")
    if moment is None or window_for(moment) != ("api-10-fail", "API 10명 실패"):
        raise SystemExit("log timestamp missed the JMeter window")
    if window_for(parse_log_time("2026-11-30T05:25:40+09:00 outside")) is not None:
        raise SystemExit("log timestamp outside the JMeter window was kept")
    if coverage(0, 4) != "absent" or coverage(4, 0) != "complete" or coverage(2, 2) != "partial":
        raise SystemExit("gap coverage labels are wrong")
    print("self-check ok")


def main(argv: list[str]) -> int:
    if "--self-check" in argv:
        self_check()
        return 0
    base_url = "http://prometheus:9090"
    out_dir = Path("load-metrics")
    timeout = 60.0
    metrics = True
    logs = True
    index = 0
    while index < len(argv):
        arg = argv[index]
        if arg == "--prometheus-url" and index + 1 < len(argv):
            base_url = argv[index + 1]
            index += 2
            continue
        if arg == "--out" and index + 1 < len(argv):
            out_dir = Path(argv[index + 1])
            index += 2
            continue
        if arg == "--timeout" and index + 1 < len(argv):
            timeout = float(argv[index + 1])
            index += 2
            continue
        if arg == "--metrics-only":
            logs = False
            index += 1
            continue
        if arg == "--logs-only":
            metrics = False
            index += 1
            continue
        raise SystemExit(
            "usage: collect_load_metrics.py [--prometheus-url URL] [--out DIR] [--timeout SEC] "
            "[--metrics-only | --logs-only] [--self-check]"
        )
    if not metrics and not logs:
        raise SystemExit("nothing to collect")
    return run(base_url, out_dir, timeout, metrics=metrics, logs=logs)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
