#!/usr/bin/env python3
"""Read presentation times for the open accounting window. No screenshots or app logs."""

import argparse
import math
import re
import shlex
import statistics
import subprocess
import time


def presented(raw):
    # SurfaceFlinger reports desired, actual and ready times in nanoseconds.
    result = set()
    for line in raw.splitlines():
        columns = line.split()
        if len(columns) == 3 and columns[1].isdigit():
            value = int(columns[1])
            if 0 < value < 2**63 - 1:
                result.add(value)
    return result


def window(raw, package):
    activity = re.escape(package) + r"/(?:com\.RichardLiu\.notionaccounting)?\.MainActivity"
    names = [
        line.split("RequestedLayerState{")[-1].split(" parentId=")[0].rstrip("}")
        for line in raw.splitlines() if package + "/" in line
    ]
    surfaces = [n for n in names if re.search(r"SurfaceView\[" + activity + r"\]", n)]
    for name in surfaces:
        if "(BLAST)" in name:
            return "UiUi", name
    for name in surfaces:
        if not name.startswith("Background for "):
            return "UiUi", name
    for name in names:
        if re.fullmatch(activity + r"(#\d+)?", name):
            return "Compose", name
    raise SystemExit("未找到应用窗口。请打开对应版本的记账首页，并确认系统支持读取显示层。")


def main():
    parser = argparse.ArgumentParser(description="采集前台记账应用的实际呈现帧间隔")
    parser.add_argument("--serial", help="有多台设备时指定 adb 设备")
    parser.add_argument("--variant", choices=["release", "preview", "debug"], default="release")
    parser.add_argument("--seconds", type=int, default=10)
    args = parser.parse_args()
    if not 2 <= args.seconds <= 120:
        parser.error("--seconds 请设为 2 至 120")
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    package = "com.RichardLiu.notionaccounting" + {
        "release": "", "preview": ".preview", "debug": ".dev",
    }[args.variant]

    def display(option):
        return subprocess.check_output(
            [*adb, "shell", "dumpsys SurfaceFlinger " + option],
            timeout=8, text=True, errors="replace",
        )

    mode, layer = window(display("--list"), package)
    latency = "--latency " + shlex.quote(layer)
    start = max(presented(display(latency)), default=0)
    print(f"{mode} · 请在当前界面连续滚动或拖动 {args.seconds} 秒，保持前台。", flush=True)
    times = set()
    until = time.monotonic() + args.seconds
    while time.monotonic() < until:
        time.sleep(min(.45, max(0, until - time.monotonic())))
        times.update(t for t in presented(display(latency)) if t > start)
    if window(display("--list"), package) != (mode, layer):
        raise SystemExit("采样期间窗口或渲染模式发生变化，请分开测量。")
    if len(times) < 10:
        raise SystemExit("可用帧不足，请持续操作并确认系统支持读取帧时间。")
    ordered = sorted(times)
    gaps = sorted((b - a) / 1e6 for a, b in zip(ordered, ordered[1:]))
    p90 = gaps[math.ceil(.9 * len(gaps)) - 1]
    print(f"{len(gaps)} 个帧间隔 · 中位数 {statistics.median(gaps):.1f} ms · "
          f"P90 {p90:.1f} ms · 超过 50 ms 的有 {sum(t > 50 for t in gaps)} 个")
    print("结果包含操作停顿，仅用于比较相同动作。")


if __name__ == "__main__":
    try:
        main()
    except FileNotFoundError:
        raise SystemExit("未找到 adb，请将 Android SDK 的 platform-tools 目录加入 PATH。")
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        raise SystemExit("读取失败，请检查 USB 调试授权和设备连接。多台设备请使用 --serial。")
