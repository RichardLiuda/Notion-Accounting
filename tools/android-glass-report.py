#!/usr/bin/env python3
"""Group NAGlass records copied from Android Studio or adb. Offline, standard library only."""

import argparse
import re
import sys

PAGES = frozenset(
    "start quick book report settings accounts plans config restore categories deleted entry "
    "add edit post refund transfer search filter newAccount account pocket rate rates newPlan "
    "plan receive range reportDay reportMonth reportTag reportList sync connect legacyReview "
    "resolve claim other".split()
)
REASONS = {"idle", "windowLimit", "superseded", "closed", "detached"}
FIELDS = re.compile(r"\b([A-Za-z]+)=([A-Za-z0-9_-]+)")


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
        if stage == "end":
            if fields.get("reason") in REASONS:
                item["reason"] = fields["reason"]
            del active[nav]
        measures = {
            "begin": ("inputUs", "mainQueueUs", "afterInputUs"),
            "model": ("totalUs",),
            "update": ("renderQueueUs", "jniUs"),
            "frame": ("queueUs", "sceneUs", "hostUs", "layoutUs", "planUs"),
            "end": ("peakUs", "firstUs", "frames", "slow"),
        }
        for key in measures.get(stage, ()):
            raw = fields.get(key, "")
            if raw.isdecimal() and len(raw) <= 18:
                item[key] = max(int(raw), item.get(key, 0))
    return result


def main():
    parser = argparse.ArgumentParser(description="按首帧耗时排列 NAGlass 切页记录，耗时单位为毫秒")
    parser.add_argument("file", nargs="?", type=argparse.FileType("r", encoding="utf-8"), default=sys.stdin)
    parser.add_argument("--top", type=int, default=20, help="显示最慢的 N 次切页")
    args = parser.parse_args()
    rows = summarize(args.file)
    if not rows:
        parser.error("没有 stage=begin 记录，请包含 NAGlass 的 INFO 级别日志")
    print("nav  transition  first  input  mainQ  afterInput  model  renderQ  jni  drawQ  scene  host  layout  plan  peak  slow/frames  end  (ms)")
    keys = ("firstUs", "inputUs", "mainQueueUs", "afterInputUs", "totalUs",
            "renderQueueUs", "jniUs", "queueUs", "sceneUs", "hostUs", "layoutUs", "planUs", "peakUs")
    for row in sorted(rows, key=lambda item: item.get("firstUs", -1), reverse=True)[:max(1, args.top)]:
        timings = [f"{row[k] / 1000:.2f}" if k in row else "-" for k in keys]
        print(row["nav"], row["from"] + "→" + row["page"], *timings,
              f"{row.get('slow', '-')}/{row.get('frames', '-')}", row["reason"])


if __name__ == "__main__":
    main()
