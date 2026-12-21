#!/usr/bin/env python3
"""Count physical maintained nonblank source lines by file type and purpose."""
from collections import defaultdict
from pathlib import Path
import os

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED = {".git", ".local", "target", "build", "node_modules", "dist", "__pycache__", ".idea"}
SOURCE = {".java", ".go", ".py", ".sql", ".yaml", ".yml", ".xml", ".json", ".sh", ".ts", ".tsx", ".css", ".html"}

def category(path):
    if "test" in path.parts or "tests" in path.parts or path.name.endswith("_test.go"):
        return "Test"
    if path.suffix in {".java", ".go", ".ts", ".tsx", ".css", ".html"}:
        return "Application"
    return "Contracts/config/tooling"

def main():
    totals = defaultdict(lambda: [0, 0])
    for directory, subdirectories, filenames in os.walk(ROOT):
        subdirectories[:] = [name for name in subdirectories if name not in EXCLUDED]
        for filename in filenames:
            path = Path(directory) / filename
            relative = path.relative_to(ROOT)
            if path.name in {"package-lock.json", "pnpm-lock.yaml"}:
                continue
            if path.suffix not in SOURCE and path.name not in {"Dockerfile", "Makefile"}:
                continue
            count = sum(bool(line.strip()) for line in path.read_text(encoding="utf-8").splitlines())
            bucket = totals[category(relative)]
            bucket[0] += 1
            bucket[1] += count
    print(f"{'Category':<28} {'Files':>6} {'Nonblank LOC':>14}")
    for name, (files, lines) in sorted(totals.items()):
        print(f"{name:<28} {files:>6} {lines:>14,}")
    print(f"{'Total':<28} {sum(t[0] for t in totals.values()):>6} {sum(t[1] for t in totals.values()):>14,}")

if __name__ == "__main__":
    main()
