#!/usr/bin/env python3
"""Power sampler for the agent benchmarks. Writes one JSON line per sample: {"t": <unix seconds>, "watts": {source: W}}.

Run it in its own terminal for the whole benchmark; the runner writes start/stop marks, energy_report.py joins them.

Sources (repeat --source; their watts are summed in the report, and kept separate here):
  rapl            Linux Intel/AMD RAPL package+DRAM counters (/sys/class/powercap). Often needs root or a udev rule.
  nvidia          NVIDIA GPUs through nvidia-smi (all GPUs summed). Works on Linux and Windows.
  cmd:<command>   Any command that prints one number, watts, on stdout: a smart plug (Shelly, Tasmota, Kasa), a wall
                  meter, `powermetrics` post-processed on macOS, HWiNFO/LibreHardwareMonitor on Windows.
  auto            rapl if readable, plus nvidia if nvidia-smi exists.

Counter sources (RAPL) are converted to watts from successive differences, so they are exact over the interval.
"""

import argparse, glob, json, os, shutil, signal, subprocess, sys, time


class RaplSource:
    name = "rapl"

    def __init__(self):
        self.domains = []
        for path in sorted(glob.glob("/sys/class/powercap/intel-rapl*/energy_uj")):
            base = os.path.dirname(path)
            # top-level packages ("intel-rapl:0") and DRAM subdomains; skip core/uncore, which the package already includes
            label = (
                open(os.path.join(base, "name")).read().strip()
                if os.path.exists(os.path.join(base, "name"))
                else ""
            )
            if label.startswith("package") or label == "dram":
                self.domains.append(
                    (path, int(open(os.path.join(base, "max_energy_range_uj")).read()))
                )
        if not self.domains:
            raise RuntimeError("no RAPL domains found")
        self.last = None
        self.read()  # must be readable now (permission errors surface here)

    def read_counters(self):
        return time.time(), [int(open(p).read()) for p, _ in self.domains]

    def read(self):
        now, counters = self.read_counters()
        previous, self.last = self.last, (now, counters)
        if previous is None:
            return None
        dt = now - previous[0]
        if dt <= 0:
            return None
        micro = 0
        for (_, wrap), before, after in zip(self.domains, previous[1], counters):
            micro += after - before if after >= before else after + wrap - before
        return micro / 1e6 / dt


class NvidiaSource:
    name = "nvidia"

    def __init__(self):
        if not shutil.which("nvidia-smi"):
            raise RuntimeError("nvidia-smi not found")
        self.read()

    def read(self):
        out = subprocess.run(
            ["nvidia-smi", "--query-gpu=power.draw", "--format=csv,noheader,nounits"],
            capture_output=True,
            text=True,
            timeout=5,
            check=True,
        ).stdout
        return sum(float(x) for x in out.split() if x.replace(".", "", 1).isdigit())


class CommandSource:
    def __init__(self, command):
        self.command = command
        self.name = "cmd"
        self.read()

    def read(self):
        out = subprocess.run(
            self.command,
            shell=True,
            capture_output=True,
            text=True,
            timeout=5,
            check=True,
        ).stdout
        return float(out.strip().split()[0])


def build_sources(specs):
    sources = []
    for spec in specs:
        if spec == "auto":
            for factory in (RaplSource, NvidiaSource):
                try:
                    sources.append(factory())
                except Exception as e:
                    print(f"auto: {factory.name} unavailable ({e})", file=sys.stderr)
        elif spec == "rapl":
            sources.append(RaplSource())
        elif spec == "nvidia":
            sources.append(NvidiaSource())
        elif spec.startswith("cmd:"):
            sources.append(CommandSource(spec[4:]))
        else:
            raise SystemExit(f"unknown source '{spec}'")
    if not sources:
        raise SystemExit(
            "no usable power source; see --help (a cmd: source can wrap any wall meter)"
        )
    names = [s.name for s in sources]
    for i, s in enumerate(sources):
        if names.count(s.name) > 1:
            s.name = f"{s.name}{names[:i].count(s.name) + 1}"
    return sources


def main(argv=None):
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument(
        "--source",
        action="append",
        default=[],
        help="rapl | nvidia | cmd:<command> | auto (default)",
    )
    ap.add_argument(
        "--interval",
        type=float,
        default=0.25,
        help="seconds between samples (default 0.25)",
    )
    ap.add_argument("--out", required=True, help="JSONL file to append samples to")
    ap.add_argument(
        "--duration",
        type=float,
        default=0,
        help="stop after N seconds (0 = until Ctrl-C)",
    )
    args = ap.parse_args(argv)
    sources = build_sources(args.source or ["auto"])
    print(
        "sampling:", ", ".join(s.name for s in sources), "->", args.out, file=sys.stderr
    )
    stop = []
    signal.signal(signal.SIGINT, lambda *_: stop.append(1))
    signal.signal(signal.SIGTERM, lambda *_: stop.append(1))
    started = time.time()
    with open(args.out, "a", buffering=1) as f:
        while not stop and (not args.duration or time.time() - started < args.duration):
            tick = time.time()
            watts = {}
            for s in sources:
                try:
                    value = s.read()
                except Exception as e:
                    print(f"{s.name}: {e}", file=sys.stderr)
                    continue
                if value is not None:
                    watts[s.name] = round(value, 3)
            if watts:
                f.write(json.dumps({"t": round(time.time(), 3), "watts": watts}) + "\n")
            time.sleep(max(0.0, args.interval - (time.time() - tick)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
