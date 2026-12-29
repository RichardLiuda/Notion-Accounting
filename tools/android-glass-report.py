#!/usr/bin/env python3
"""Group NAGlass records copied from Android Studio or adb. Offline, standard library only."""

import argparse
import re
import statistics
import sys

PAGES = frozenset(
    "start quick quickTile book report settings accounts plans config restore categories deleted entry "
    "add edit post refund transfer search filter newAccount account pocket rate rates newPlan "
    "plan receive range reportDay reportMonth reportTag reportList sync connect legacyReview "
    "resolve claim paymentAlerts other".split()
)
REASONS = {"idle", "windowLimit", "superseded", "closed", "detached"}
FIELDS = re.compile(r"\b([A-Za-z]+)=([A-Za-z0-9_-]+)")
GRAPHICS = (
    "hostUs", "acquireUs", "analysisUs", "resourceUs", "atlasUs",
    "compositeUs", "finalEncodeUs", "submitUs", "presentUs",
)


def number(fields, key):
    raw = fields.get(key, "")
    return int(raw) if raw.isdecimal() and len(raw) <= 18 else None


def summarize(lines):
    """Keep only the timings inside each begin/end pair, even when two transitions interleave."""
    active = {}
    result = []
    for line in lines:
        if "stage=" not in line:
            continue
        fields = dict(FIELDS.findall(line))
        stage = fields.get("stage")
        if stage == "renderer" and "mode" in fields:
            active.clear()
            continue
        nav = fields.get("nav", "")
        if not nav.isdecimal() or len(nav) > 18:
            continue
        if stage == "begin":
            item = {"nav": nav, "reason": "partial"}
            for key in ("from", "page"):
                page = fields.get(key)
                item[key] = page if page in PAGES else "other"
            active[nav] = item
            result.append(item)
        if nav not in active:
            continue
        item = active[nav]
        if stage == "frame":
            # An exported fragment may end before the window's end record.
            elapsed = number(fields, "elapsedUs")
            if elapsed is not None:
                if fields.get("responding") == "true":
                    item.setdefault("responseUs", elapsed)
                if fields.get("first") == "true":
                    item.setdefault("firstUs", elapsed)
            # Keep one submitted frame intact. Independent column maxima would
            # associate IPR's sequence number with the wrong upload or present.
            host = number(fields, "hostUs")
            if (number(fields, "submitted") and host is not None and
                    host > item.get("graphics", {}).get("hostUs", -1)):
                keys = GRAPHICS + ("seq", "iprSeq", "rasters", "rasterPixels", "poolAlloc")
                item["graphics"] = {k: v for k in keys if (v := number(fields, k)) is not None}
        if stage == "end":
            if fields.get("reason") in REASONS:
                item["reason"] = fields["reason"]
            del active[nav]
        measures = {
            "begin": ("inputUs", "mainQueueUs", "afterInputUs"),
            "model": ("totalUs",),
            "update": ("renderQueueUs", "jniUs"),
            "frame": ("queueUs", "sceneUs", "hostUs", "layoutUs", "planUs"),
            "end": ("peakUs", "firstUs", "responseUs", "frames", "slow"),
        }
        for key in measures.get(stage, ()):
            value = number(fields, key)
            if value is not None:
                item[key] = max(value, item.get(key, 0))
    return result


def timing(value):
    return "-" if value is None else f"{value / 1000:.2f}"


def route_report(rows):
    print("transition  ready/requests  firstSeen  repeatMedian  maxReady  (ms)")
    groups = {}
    for item in rows:
        key = item["from"] + "→" + item["page"]
        groups.setdefault(key, []).append(item.get("firstUs"))
    for route, samples in groups.items():
        valid = [v for v in samples if v is not None]
        repeat = [v for v in samples[1:] if v is not None]
        print(route, f"{len(valid)}/{len(samples)}", timing(samples[0]),
              timing(statistics.median(repeat) if repeat else None), timing(max(valid, default=None)))


def main():
    parser = argparse.ArgumentParser(description="按首帧耗时排列 NAGlass 切页记录，耗时单位为毫秒")
    parser.add_argument("file", nargs="?", type=argparse.FileType("r", encoding="utf-8"), default=sys.stdin)
    parser.add_argument("--top", type=int, default=20, help="显示最慢的 N 次切页")
    view = parser.add_mutually_exclusive_group()
    view.add_argument("--graphics", action="store_true", help="显示每次切页中主循环最慢的已提交帧")
    view.add_argument("--routes", action="store_true", help="按起止页面区分首次样本和后续中位数")
    args = parser.parse_args()
    rows = summarize(args.file)
    if not rows:
        parser.error("没有 stage=begin 记录，请包含 NAGlass 的 INFO 级别日志")
    if args.routes:
        route_report(rows)
        return
    if args.graphics:
        print("nav  transition  seq  iprSeq  host  acquire  analysis  resource  atlas  composite  encode  submit  present  rasters  pixels  alloc  (ms)")
        submitted = [row for row in rows if "graphics" in row]
        if not submitted:
            parser.error("未发现已提交帧，请使用 2.2.5 或更高版本的 NAGlass 日志")
        for row in sorted(submitted, key=lambda item: -item["graphics"]["hostUs"])[:max(1, args.top)]:
            g = row["graphics"]
            print(row["nav"], row["from"] + "→" + row["page"], g.get("seq", "-"), g.get("iprSeq", "-"),
                  *(timing(g.get(key)) for key in GRAPHICS),
                  *(g.get(key, "-") for key in ("rasters", "rasterPixels", "poolAlloc")))
        return
    print("nav  transition  first  response  input  mainQ  afterInput  model  renderQ  jni  drawQ  scene  host  layout  plan  peak  slow/frames  end  (ms)")
    keys = ("firstUs", "responseUs", "inputUs", "mainQueueUs", "afterInputUs", "totalUs",
            "renderQueueUs", "jniUs", "queueUs", "sceneUs", "hostUs", "layoutUs", "planUs", "peakUs")
    for row in sorted(rows, key=lambda item: item.get("firstUs", -1), reverse=True)[:max(1, args.top)]:
        timings = [timing(row.get(k)) for k in keys]
        print(row["nav"], row["from"] + "→" + row["page"], *timings,
              f"{row.get('slow', '-')}/{row.get('frames', '-')}", row["reason"])


if __name__ == "__main__":
    main()
