#!/usr/bin/env python3
"""Zero-dependency automated release notes generator for SkyDive.

Reads VERSION, inspects git commit history since the previous v* tag (or uses
the curated initial v1.0.0 summary if no prior tag exists), writes structured
RELEASE_NOTES.md, updates CHANGELOG.md idempotently, and optionally writes the
current release body to ``--output``.
"""

from __future__ import annotations

import argparse
import datetime as dt
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
VERSION_FILE = ROOT / "VERSION"
RELEASE_NOTES_FILE = ROOT / "RELEASE_NOTES.md"
CHANGELOG_FILE = ROOT / "CHANGELOG.md"


def _git(args: list[str]) -> str:
    try:
        res = subprocess.run(
            ["git", *args],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        return res.stdout.strip() if res.returncode == 0 else ""
    except OSError:
        return ""


def _previous_tag(current_tag: str) -> str:
    tags = [t.strip() for t in _git(["tag", "-l", "v*", "--sort=-v:refname"]).splitlines() if t.strip()]
    for t in tags:
        if t != current_tag:
            return t
    return ""


def _categorize_commits(commits: list[str]) -> dict[str, list[str]]:
    buckets: dict[str, list[str]] = {
        "New Features": [],
        "Performance & Speed Improvements": [],
        "UI & Design Updates": [],
        "Fixes & Platform Stability": [],
        "Build & Platforms": [],
    }
    for msg in commits:
        clean = msg.strip()
        if not clean or "[skip ci]" in clean.lower() or clean.lower().startswith("chore(release):"):
            continue
        low = clean.lower()
        if low.startswith(("feat", "add")):
            buckets["New Features"].append(clean)
        elif low.startswith(("perf", "opt")) or "speed" in low or "latency" in low or "fast" in low:
            buckets["Performance & Speed Improvements"].append(clean)
        elif low.startswith(("ui", "design", "style")) or "theme" in low:
            buckets["UI & Design Updates"].append(clean)
        elif low.startswith(("ci", "build", "chore", "release")):
            buckets["Build & Platforms"].append(clean)
        else:
            buckets["Fixes & Platform Stability"].append(clean)
    return buckets


def _build_release_notes(version: str, tag: str, date_str: str) -> str:
    prev = _previous_tag(tag)
    if prev:
        raw_log = _git(["log", f"{prev}..HEAD", "--pretty=format:%s"])
        commits = [line for line in raw_log.splitlines() if line.strip()]
    else:
        commits = []

    if not commits and RELEASE_NOTES_FILE.exists():
        existing = RELEASE_NOTES_FILE.read_text(encoding="utf-8").strip()
        if existing.startswith(f"# SkyDive v{version}"):
            return existing + "\n"

    buckets = _categorize_commits(commits)
    if not any(buckets.values()):
        buckets["New Features"] = [f"Automated SkyDive {tag} build with persistent release signing."]
        buckets["Performance & Speed Improvements"] = ["R8-optimized release APK with pooled HTTP/2 networking and sub-25ms instant commands."]

    lines = [
        f"# SkyDive v{version}",
        "",
        f"**Release Date:** {date_str}  ",
        f"**Tag:** `{tag}`",
        "",
        "## ✨ Highlights",
        f"- Official **SkyDive {tag}** release signed with our permanent release keystore for seamless **in-place updates (no uninstall required)**.",
        "",
    ]
    emoji_map = {
        "New Features": "🚀",
        "Performance & Speed Improvements": "⚡",
        "UI & Design Updates": "🎨",
        "Fixes & Platform Stability": "🛠️",
        "Build & Platforms": "🏗️",
    }
    for section, items in buckets.items():
        if not items:
            continue
        lines.append(f"## {emoji_map.get(section, '•')} {section}")
        for item in items[:25]:
            lines.append(f"- {item}")
        lines.append("")

    lines.extend(
        [
            "## 🔒 Security & Seamless Updates",
            "- Signed with SkyDive's permanent release keystore (SHA-256 verified).",
            f"- Monotonic `versionCode` guarantees `{f'SkyDive-v{version}.apk'}` installs straight over previous releases without uninstalling.",
            "",
            "## 📦 Downloads & Checksums",
            f"- **Android APK:** `SkyDive-v{version}.apk` (API 26+)",
            "- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)",
            "",
        ]
    )
    return "\n".join(lines)


def _update_changelog(version: str, date_str: str, notes: str) -> None:
    heading = f"## [{version}] - {date_str}"
    existing = CHANGELOG_FILE.read_text(encoding="utf-8") if CHANGELOG_FILE.exists() else "# Changelog\n\n"
    if f"## [{version}]" in existing:
        return
    summary_bullets = [ln for ln in notes.splitlines() if ln.startswith("- ")][:6]
    block = "\n".join([heading, *(summary_bullets or ["- Automated release."]), ""])
    if "\n\n" in existing:
        header, rest = existing.split("\n\n", 1)
        updated = f"{header}\n\n{block}\n{rest.lstrip()}"
    else:
        updated = f"# Changelog\n\n{block}\n"
    CHANGELOG_FILE.write_text(updated, encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate structured SkyDive release notes.")
    parser.add_argument("--version", default="", help="Semantic version override (default: read VERSION)")
    parser.add_argument("--output", default="", help="Optional path to write release body markdown")
    parser.add_argument("--check", action="store_true", help="Validate VERSION and RELEASE_NOTES.md only")
    args = parser.parse_args()

    version = (args.version or (VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else "1.0.0")).lstrip("v")
    if args.check:
        if not VERSION_FILE.exists():
            print("ERROR: VERSION file missing", file=sys.stderr)
            return 1
        if not RELEASE_NOTES_FILE.exists():
            print("ERROR: RELEASE_NOTES.md missing", file=sys.stderr)
            return 1
        print(f"OK: VERSION={version}, RELEASE_NOTES.md present")
        return 0

    tag = f"v{version}"
    date_str = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d")
    notes = _build_release_notes(version, tag, date_str)
    RELEASE_NOTES_FILE.write_text(notes, encoding="utf-8")
    _update_changelog(version, date_str, notes)
    if args.output:
        pathlib.Path(args.output).write_text(notes, encoding="utf-8")
    print(f"Generated RELEASE_NOTES.md and updated CHANGELOG.md for {tag}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
