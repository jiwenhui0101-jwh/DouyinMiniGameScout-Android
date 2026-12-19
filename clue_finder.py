#!/usr/bin/env python3
"""Offline keyword-based clue finder for readable game resource files."""
from __future__ import annotations
import argparse
import csv
import os
import re
import sys
from pathlib import Path

TEXT_EXTENSIONS = {".js", ".mjs", ".cjs", ".ts", ".json", ".json5", ".html", ".htm", ".css", ".txt", ".xml", ".yaml", ".yml", ".md", ".ini", ".properties", ".cfg", ".config"}
BLOCKED_ROOTS = {"/", "/data", "/data/data", "/data/user", "/system", "/proc", "/dev", "/sdcard", "/storage/emulated/0", "/data/user/0/com.ss.android.ugc.aweme"}
SENSITIVE_PARTS = {"shared_prefs", "sharedpreferences", "cookies", "cookie", "login", "logins", "account", "accounts", "auth", "authentication", "token", "tokens", "credential", "credentials", "keystore", "keychain", "payment", "payments", "wallet", "billing", "identity", "identities", "sessions", "session"}
KEYWORDS = [
    "彩蛋", "隐藏", "秘密", "解锁", "暗号", "密码", "隐藏关卡", "隐藏结局", "真结局", "特殊结局", "奖励", "成就", "线索", "神秘", "剧情", "机关", "宝箱", "隐藏道具",
    "easter.?egg", "hidden", "secret", "unlock", "bonus", "reward", "achievement", "true.?ending", "secret.?ending", "debug", "test.?level", "hidden.?level", "clue", "mystery",
]
PATTERN = re.compile("|".join(f"(?:{item})" for item in KEYWORDS), re.IGNORECASE)


def sensitive(path: Path) -> bool:
    return any(any(token in part.casefold() for token in SENSITIVE_PARTS) for part in path.parts)


def main() -> int:
    parser = argparse.ArgumentParser(description="Search readable text resources for likely story/secret/unlock clues.")
    parser.add_argument("root", help="Specific unpacked/readable resource folder")
    parser.add_argument("--out", default="./scout-output/clues.csv", help="CSV output path")
    parser.add_argument("--max-file-mb", type=float, default=4, help="Skip text files larger than this size (default: 4 MB)")
    parser.add_argument("--max-hits", type=int, default=5000, help="Stop after this many matches")
    args = parser.parse_args()
    root = Path(args.root).expanduser()
    try:
        root = root.resolve(strict=True)
    except OSError as exc:
        print(f"[ERROR] Cannot access root: {exc}", file=sys.stderr)
        return 2
    if not root.is_dir() or str(root) in BLOCKED_ROOTS or sensitive(root):
        print("[ERROR] Choose a non-sensitive resource directory.", file=sys.stderr)
        return 2
    out = Path(args.out).expanduser()
    out.parent.mkdir(parents=True, exist_ok=True)
    hits = skipped = files_checked = 0
    max_bytes = int(args.max_file_mb * 1024 * 1024)
    with out.open("w", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=["relative_path", "line", "keyword", "context"])
        writer.writeheader()
        for current, dirs, files in os.walk(root, followlinks=False):
            current_path = Path(current)
            dirs[:] = [d for d in dirs if not (current_path / d).is_symlink() and not sensitive(Path(d))]
            for name in files:
                path = current_path / name
                if path.is_symlink() or path.suffix.lower() not in TEXT_EXTENSIONS or sensitive(path.relative_to(root)):
                    continue
                try:
                    if path.stat().st_size > max_bytes:
                        skipped += 1
                        continue
                    content = path.read_text(encoding="utf-8", errors="replace")
                    files_checked += 1
                    for line_no, line in enumerate(content.splitlines(), start=1):
                        matches = list(PATTERN.finditer(line))
                        if not matches:
                            continue
                        unique = sorted({m.group(0) for m in matches}, key=str.casefold)
                        context = re.sub(r"\s+", " ", line).strip()[:300]
                        for word in unique:
                            writer.writerow({"relative_path": path.relative_to(root).as_posix(), "line": line_no, "keyword": word, "context": context})
                            hits += 1
                            if hits >= args.max_hits:
                                break
                        if hits >= args.max_hits:
                            break
                except OSError:
                    skipped += 1
                if hits >= args.max_hits:
                    break
            if hits >= args.max_hits:
                break
    print(f"[OK] Checked {files_checked} readable text files; found {hits} keyword matches; skipped {skipped} oversized/unreadable files.")
    print(f"[OK] Results: {out}")
    print("[NOTE] Matches are candidates for manual review, not proof of a real hidden feature.")
    print("[NOTE] Encrypted, compressed, compiled, or server-side content is not decoded by this tool.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
