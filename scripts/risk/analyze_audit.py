#!/usr/bin/env python3
"""risk.audit 로그를 읽어 오탐 후보와 임계값 여유를 표로 뽑는다.

왜 필요한가:
  임계값은 실사용 트래픽 없이 정한 제안값이다(기획서 6-1). 정상 흐름을 돌려 모은
  기록에서 (1) 제한·차단된 요청이 있었는지 — 오탐 후보, (2) 신호가 임계를 간신히
  넘었는지 한참 넘었는지 — 임계값을 올릴지 내릴지의 근거, 를 봐야 한다.

입력:
  docker logs map-project-user 2>&1 | grep risk.audit > audit.log
  또는 Grafana 에서 {service="user"} |~ "risk.audit" 로 내려받은 파일.
  줄 앞에 시각·로거 이름 등이 붙어 있어도 된다. "risk.audit" 뒤만 읽는다.

사용:
  python3 scripts/risk/analyze_audit.py audit.log
  python3 scripts/risk/analyze_audit.py audit.log other.log > report.md
  cat audit.log | python3 scripts/risk/analyze_audit.py -

출력: 마크다운. docs/risk/normal-scenarios.md 의 「알려진 오탐」·「조정 내역」에 옮겨 쓴다.

기록에는 내부 사용자 번호만 있고 토큰·본문은 없다. 그래도 결과를 공유할 때는
user_id 열을 지울지 판단한다(--hide-user).
"""
from __future__ import annotations

import argparse
import re
import statistics
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass, field

LINE = re.compile(r"risk\.audit\s+(?P<body>.*)$")
FIELD = re.compile(r"(\w+)=(\[[^\]]*\]|\S+)")
SIGNAL = re.compile(r"(?P<code>[A-Z_]+)(?:\((?P<obs>\d+)/(?P<thr>\d+)\))?")
# 경로의 숫자·UUID 조각을 묶어 같은 API 끼리 모은다.
ID_SEGMENT = re.compile(
    r"/(\d+|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|job-[\w-]+)(?=/|$)")

RESTRICTIVE = {"THROTTLE", "BLOCK"}


@dataclass
class Record:
    user_id: str
    method: str
    path: str
    score: int
    level: str
    signals: list[tuple[str, int | None, int | None]]
    decision: str
    degraded: bool
    policy_version: str
    evaluated_at: str
    raw: str = field(repr=False)

    @property
    def route(self) -> str:
        return f"{self.method} {ID_SEGMENT.sub('/{id}', self.path)}"


def parse_line(line: str) -> Record | None:
    m = LINE.search(line.rstrip("\n"))
    if not m:
        return None
    fields = dict(FIELD.findall(m.group("body")))
    if "decision" not in fields:
        return None
    signals: list[tuple[str, int | None, int | None]] = []
    raw_signals = fields.get("signals", "[]").strip("[]")
    for part in filter(None, (p.strip() for p in raw_signals.split(","))):
        s = SIGNAL.fullmatch(part)
        if not s:
            continue
        obs = int(s.group("obs")) if s.group("obs") else None
        thr = int(s.group("thr")) if s.group("thr") else None
        signals.append((s.group("code"), obs, thr))
    try:
        score = int(fields.get("score", "0"))
    except ValueError:
        score = 0
    return Record(
        user_id=fields.get("user_id", "null"),
        method=fields.get("method", "?"),
        path=fields.get("path", "?"),
        score=score,
        level=fields.get("level", "?"),
        signals=signals,
        decision=fields["decision"],
        degraded=fields.get("degraded", "false") == "true",
        policy_version=fields.get("policy_version", "?"),
        evaluated_at=fields.get("evaluated_at", ""),
        raw=line.strip(),
    )


def read(paths: list[str]) -> tuple[list[Record], int]:
    records: list[Record] = []
    skipped = 0
    for path in paths:
        stream = sys.stdin if path == "-" else open(path, encoding="utf-8", errors="replace")
        try:
            for line in stream:
                if "risk.audit" not in line:
                    continue
                rec = parse_line(line)
                if rec is None:
                    skipped += 1
                else:
                    records.append(rec)
        finally:
            if stream is not sys.stdin:
                stream.close()
    return records, skipped


def table(headers: list[str], rows: list[list[object]]) -> str:
    out = ["| " + " | ".join(headers) + " |", "|" + "---|" * len(headers)]
    out += ["| " + " | ".join(str(c) for c in row) + " |" for row in rows]
    return "\n".join(out)


def pct(n: int, total: int) -> str:
    return f"{n / total * 100:.1f}%" if total else "-"


def report(records: list[Record], skipped: int, hide_user: bool) -> str:
    total = len(records)
    lines: list[str] = ["# risk.audit 분석", ""]
    if not total:
        lines.append("읽은 기록이 없다. 입력에 `risk.audit` 줄이 있는지 확인한다.")
        return "\n".join(lines)

    versions = sorted({r.policy_version for r in records})
    times = sorted(r.evaluated_at for r in records if r.evaluated_at)
    lines += [
        f"- 기록 {total}건 (읽지 못한 줄 {skipped}건)",
        f"- 정책 판: {', '.join(versions)}",
        f"- 구간: {times[0]} ~ {times[-1]}" if times else "- 구간: 알 수 없음",
        f"- 사용자 수: {len({r.user_id for r in records})}",
        "",
    ]

    # 1. 판정 분포
    decisions = Counter(r.decision for r in records)
    lines += ["## 1. 판정 분포", ""]
    lines.append(table(["판정", "건수", "비율"],
                       [[d, n, pct(n, total)] for d, n in decisions.most_common()]))
    degraded = sum(r.degraded for r in records)
    lines += ["", f"평가 불가(degraded): {degraded}건 ({pct(degraded, total)})", ""]

    # 2. 오탐 후보
    restricted = [r for r in records if r.decision in RESTRICTIVE]
    lines += ["## 2. 제한·차단된 요청 — 오탐 후보", ""]
    if not restricted:
        lines += ["없음. 이 기록이 정상 흐름만 담고 있다면 오탐 0건이다.", ""]
    else:
        lines += [
            f"{len(restricted)}건. 정상 흐름을 돌려 모은 기록이라면 **전부 오탐**이다. "
            "의도적으로 위험 행동을 섞었다면 그 줄은 빼고 센다.",
            "",
        ]
        by_route: dict[str, list[Record]] = defaultdict(list)
        for r in restricted:
            by_route[(r.route, r.decision)].append(r)
        rows = []
        for (route, decision), group in sorted(by_route.items(), key=lambda kv: -len(kv[1])):
            sig = Counter(code for r in group for code, _, _ in r.signals)
            rows.append([route, decision, len(group),
                         len({r.user_id for r in group}),
                         ", ".join(f"{c}×{n}" for c, n in sig.most_common())])
        lines.append(table(["경로", "판정", "건수", "사용자 수", "발동 신호"], rows))
        lines += ["", "처음 몇 건 (시간순):", "", "```"]
        for r in sorted(restricted, key=lambda r: r.evaluated_at)[:10]:
            raw = re.sub(r"user_id=\S+", "user_id=*", r.raw) if hide_user else r.raw
            lines.append(raw[raw.find("risk.audit"):])
        lines += ["```", ""]

    # 3. 신호별 임계 여유
    lines += ["## 3. 신호별 관측값 / 임계값", "",
              "관측값 ÷ 임계값. 1.0 이면 간신히 넘은 것, 2.0 이면 두 배를 넘은 것이다. "
              "정상 흐름에서 1.0 근처에 몰려 있으면 임계값을 조금 올려 오탐을 없앨 수 있고, "
              "정상 흐름인데 한참 넘는다면 임계값보다 무엇을 세는지(경로·메서드)를 다시 봐야 한다.", ""]
    ratios: dict[str, list[float]] = defaultdict(list)
    derived: Counter[str] = Counter()
    thresholds: dict[str, set[int]] = defaultdict(set)
    for r in records:
        for code, obs, thr in r.signals:
            if code in ("NO_SIGNAL", "EVAL_UNAVAILABLE"):
                continue
            if obs is None or not thr:
                derived[code] += 1
                continue
            ratios[code].append(obs / thr)
            thresholds[code].add(thr)
    if not ratios and not derived:
        lines += ["발동한 신호 없음.", ""]
    else:
        rows = []
        for code, values in sorted(ratios.items()):
            rows.append([code, ", ".join(map(str, sorted(thresholds[code]))), len(values),
                         f"{min(values):.2f}", f"{statistics.median(values):.2f}", f"{max(values):.2f}"])
        for code, n in sorted(derived.items()):
            rows.append([code, "파생", n, "-", "-", "-"])
        lines.append(table(["신호", "임계", "발동 건수", "최소", "중앙", "최대"], rows))
        lines.append("")

    # 4. 경로별
    lines += ["## 4. 경로별 판정", ""]
    by_route_all: dict[str, Counter[str]] = defaultdict(Counter)
    for r in records:
        by_route_all[r.route][r.decision] += 1
    all_decisions = [d for d, _ in decisions.most_common()]
    rows = [[route] + [c.get(d, 0) for d in all_decisions] + [sum(c.values())]
            for route, c in sorted(by_route_all.items(), key=lambda kv: -sum(kv[1].values()))]
    lines.append(table(["경로"] + all_decisions + ["합계"], rows))
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("files", nargs="+", help="로그 파일. - 는 표준 입력")
    parser.add_argument("--hide-user", action="store_true", help="예시 줄의 user_id 를 가린다")
    args = parser.parse_args()
    records, skipped = read(args.files)
    print(report(records, skipped, args.hide_user))
    return 0


if __name__ == "__main__":
    sys.exit(main())
