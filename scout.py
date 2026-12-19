#!/usr/bin/env python3
"""Read-only inventory tool for user-selected Android game resource folders."""
from __future__ import annotations
import argparse
import csv
import hashlib
import json
import os
import re
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

SENSITIVE_PARTS = {
    "shared_prefs", "sharedpreferences", "cookies", "cookie", "login", "logins",
    "account", "accounts", "auth", "authentication", "token", "tokens",
    "credential", "credentials", "keystore", "keychain", "payment", "payments",
    "wallet", "billing", "identity", "identities", "sessions", "session",
}
BLOCKED_ROOTS = {"/", "/data", "/data/data", "/data/user", "/system", "/proc", "/dev", "/sdcard", "/storage/emulated/0", "/data/user/0/com.ss.android.ugc.aweme"}


def is_sensitive_path(path: Path) -> bool:
    return any(any(token in part.casefold() for token in SENSITIVE_PARTS) for part in path.parts)


def sha256_file(path: Path, chunk_size: int = 1024 * 1024) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while True:
            chunk = stream.read(chunk_size)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def cmd_scan(args: argparse.Namespace) -> int:
    root = Path(args.root).expanduser()
    try:
        root = root.resolve(strict=True)
    except OSError as exc:
        print(f"[ERROR] Cannot access root: {exc}", file=sys.stderr)
        return 2
    if not root.is_dir():
        print("[ERROR] ROOT must be an existing directory.", file=sys.stderr)
        return 2
    if str(root) in BLOCKED_ROOTS:
        print("[ERROR] Refusing to scan a broad system/app root. Choose a specific game resource subfolder.", file=sys.stderr)
        return 2
    if is_sensitive_path(root):
        print("[ERROR] The selected root looks privacy-sensitive; choose a game asset/resource folder instead.", file=sys.stderr)
        return 2

    out = Path(args.out).expanduser()
    out.mkdir(parents=True, exist_ok=True)
    manifest = out / "manifest.csv"
    ext_counts: Counter[str] = Counter()
    largest: list[dict] = []
    file_count = skipped = total_bytes = 0
    max_bytes = int(args.max_file_mb * 1024 * 1024)

    with manifest.open("w", newline="", encoding="utf-8-sig") as csv_file:
        writer = csv.DictWriter(csv_file, fieldnames=["relative_path", "size_bytes", "modified_utc", "extension", "sha256"], extrasaction="ignore")
        writer.writeheader()
        for current, dirs, files in os.walk(root, followlinks=False):
            current_path = Path(current)
            dirs[:] = [d for d in dirs if not (current_path / d).is_symlink() and not is_sensitive_path(Path(d))]
            for filename in files:
                path = current_path / filename
                try:
                    if path.is_symlink() or is_sensitive_path(path.relative_to(root)):
                        skipped += 1
                        continue
                    stat = path.stat(follow_symlinks=False)
                    if not path.is_file() or stat.st_size > max_bytes:
                        skipped += 1
                        continue
                    rel = path.relative_to(root).as_posix()
                    ext = path.suffix.lower() or "[no extension]"
                    digest = sha256_file(path) if not args.no_hash else ""
                    modified = datetime.fromtimestamp(stat.st_mtime, timezone.utc).isoformat(timespec="seconds")
                    writer.writerow({"relative_path": rel, "size_bytes": stat.st_size, "modified_utc": modified, "extension": ext, "sha256": digest})
                    file_count += 1
                    total_bytes += stat.st_size
                    ext_counts[ext] += 1
                    largest.append({"path": rel, "size_bytes": stat.st_size})
                    if file_count >= args.max_files:
                        print(f"[WARN] Reached max-files limit: {args.max_files}")
                        break
                except (OSError, ValueError):
                    skipped += 1
            if file_count >= args.max_files:
                break

    largest.sort(key=lambda item: item["size_bytes"], reverse=True)
    summary = {
        "tool": "DouyinMiniGameScout",
        "version": "0.1.0",
        "scanned_at_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "root_label": root.name,
        "files_indexed": file_count,
        "files_skipped": skipped,
        "total_indexed_bytes": total_bytes,
        "hashing_enabled": not args.no_hash,
        "extension_counts": dict(ext_counts.most_common()),
        "largest_files": largest[:20],
        "privacy_note": "Only relative paths and file metadata/hashes were recorded. File contents were not copied or uploaded.",
    }
    (out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"[OK] Indexed {file_count} files; skipped {skipped}.")
    print(f"[OK] Manifest: {manifest}")
    print(f"[OK] Summary:  {out / 'summary.json'}")
    print("[INFO] This scan is read-only; it does not modify or upload game files.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(prog="scout.py", description="Read-only inventory for a user-selected Android game resource folder.")
    sub = parser.add_subparsers(dest="command", required=True)
    scan = sub.add_parser("scan", help="Create a CSV inventory and SHA-256 hashes.")
    scan.add_argument("root", help="Specific resource folder to inspect; do not pass the whole app/system directory.")
    scan.add_argument("--out", default="./scout-output", help="Output directory (default: ./scout-output)")
    scan.add_argument("--max-file-mb", type=float, default=64, help="Skip files larger than this size (default: 64 MB)")
    scan.add_argument("--max-files", type=int, default=20000, help="Maximum files to index (default: 20000)")
    scan.add_argument("--no-hash", action="store_true", help="Skip SHA-256 calculation for a faster inventory.")
    scan.set_defaults(func=cmd_scan)
    args = parser.parse_args()
    return args.func(args)

if __name__ == "__main__":
    raise SystemExit(main())
