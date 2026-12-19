#!/usr/bin/env python3
"""Best-effort automatic Douyin mini-app cache watcher for rooted Android/Termux."""
from __future__ import annotations
import argparse, json, re, shlex, subprocess, sys, time, zipfile
from datetime import datetime
from pathlib import Path

PKG = "com.ss.android.ugc.aweme"
APP = f"/data/user/0/{PKG}"
EXT = f"/storage/emulated/0/Android/data/{PKG}/files"
HINTS = ("cache", "miniapp", "minigame", "game", "webview", "download", "bundle", "package")
BLOCK = ("shared_prefs", "sharedpreferences", "cookie", "login", "account", "auth", "token",
         "credential", "keystore", "keychain", "payment", "wallet", "billing", "identity",
         "session", "database", "indexeddb", "local storage")
BADNAME = ("cookie", "login", "web data", "history", "token", "credential", "analytics",
           "crash", "metrics", "trace", "session", "identity", "payment")
BADEXT = {".db", ".sqlite", ".sqlite3", ".wal", ".shm", ".log"}
ACT_RE = re.compile(r"mini.?app|mini.?game|micro.?app|MainProcessProxyActivity", re.I)
PROC_RE = re.compile(r":\s*(?:miniapp|mini_app|minigame|mini_game)[A-Za-z0-9_]*", re.I)

def su(cmd, timeout=30):
    p = subprocess.run(["su", "-c", cmd], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if p.returncode and not p.stdout:
        raise RuntimeError(p.stderr.decode("utf-8", "replace").strip() or f"root command error {p.returncode}")
    return p.stdout.decode("utf-8", "replace")

def blocked(path):
    parts = [x.strip().casefold() for x in path.casefold().split("/") if x.strip()]
    return (any(t in x for x in parts for t in BLOCK) or
            any(t in (parts[-1] if parts else "") for t in BADNAME) or
            Path(parts[-1] if parts else "").suffix.casefold() in BADEXT)

def foreground():
    out = su("dumpsys activity activities 2>/dev/null; dumpsys window windows 2>/dev/null; echo --PS--; ps -A 2>/dev/null", 15)
    lines = [x.strip() for x in out.splitlines()
             if PKG in x and any(k in x.lower() for k in ("resumed", "top", "focus", "activityrecord"))]
    activity = " | ".join(lines[-4:])
    processes = [x.strip() for x in out.splitlines() if PKG in x and PROC_RE.search(x)]
    active = bool(lines) and (bool(ACT_RE.search(activity)) or bool(processes))
    return active, activity, " | ".join(processes[-5:])

def find_dirs():
    found = set()
    for root in (APP, EXT):
        q = shlex.quote(root)
        # Only directories with cache/runtime/resource hints are enumerated; app root is not copied.
        out = su(f"if [ -d {q} ]; then find {q} -maxdepth 6 -type d 2>/dev/null; fi", 35)
        for d in out.splitlines():
            d = d.strip()
            base = d.rsplit("/", 1)[-1].casefold()
            if d and any(h in base for h in HINTS) and not blocked(d):
                found.add(d)
    for d in (f"{APP}/app_webview/Default/Cache",
              f"{APP}/app_webview/Default/Code Cache",
              f"{APP}/app_webview/Default/Service Worker/CacheStorage"):
        if blocked(d):
            continue
        try:
            su(f"[ -d {shlex.quote(d)} ]", 5)
            found.add(d)
        except Exception:
            pass
    return sorted(found, key=lambda x: (x.count("/"), x))[:100]

def snapshot(dirs, depth=7):
    files = {}
    for d in dirs:
        if blocked(d): continue
        q = shlex.quote(d)
        cmd = (f"if [ -d {q} ]; then find {q} -maxdepth {depth} -type f 2>/dev/null | "
               "while IFS= read -r f; do "
               "case \"$f\" in *Cookie*|*cookie*|*'Login Data'*|*'Web Data'*|*History*|*Token*|*token*|*account*|*session*|*analytics*|*crash*|*metrics*|*trace*) continue;; esac; "
               "v=$(stat -c '%s %Y' \"$f\" 2>/dev/null) || continue; printf '%s\\t%s\\n' \"$f\" \"$v\"; done; fi")
        try: output = su(cmd, 50)
        except Exception: continue
        for line in output.splitlines():
            try:
                path, meta = line.rsplit("\t", 1)
                size, mtime = map(int, meta.split()[:2])
                if not blocked(path): files[path] = (size, mtime)
            except (ValueError, TypeError): pass
    return files

def copy_root(src, dst):
    dst.parent.mkdir(parents=True, exist_ok=True)
    try:
        with dst.open("wb") as f:
            p = subprocess.run(["su", "-c", f"cat {shlex.quote(src)}"], stdout=f, stderr=subprocess.PIPE, timeout=90)
        return p.returncode == 0
    except Exception: return False

def pack(changes, outdir, activity, processes, started, a):
    name = "capture_" + datetime.now().astimezone().strftime("%Y%m%d_%H%M%S")
    stage = outdir / name
    stage.mkdir(parents=True, exist_ok=True)
    manifest, total = [], 0
    priority = lambda item: (0 if any(k in item[0].lower() for k in ("miniapp","minigame","game","bundle","package","cache")) else 1, -item[1][0])
    for src, (size, mt) in sorted(changes.items(), key=priority):
        if len(manifest) >= a.max_files or total >= a.max_total_mb*1048576: break
        if size > a.max_file_mb*1048576 or blocked(src): continue
        rel = ("app/" + src[len(APP)+1:] if src.startswith(APP+"/") else
               "external/" + src[len(EXT)+1:] if src.startswith(EXT+"/") else "other/" + Path(src).name)
        dst = stage / rel
        if copy_root(src, dst):
            actual = dst.stat().st_size
            if actual == 0 and size: dst.unlink(missing_ok=True); continue
            total += actual
            manifest.append({"path": rel, "size": actual, "mtime": mt})
        else: dst.unlink(missing_ok=True)
    if not manifest:
        try: stage.rmdir()
        except OSError: pass
        return None
    info = {
        "tool": "DouyinMiniGameScout", "version": "0.2.0-auto-probe", "package": PKG,
        "started_local": started, "finished_local": datetime.now().astimezone().isoformat(timespec="seconds"),
        "activity_excerpt": activity[-600:], "process_excerpt": processes[-400:],
        "file_count": len(manifest), "total_bytes": total, "manifest": manifest,
        "privacy": "No cookies, credential/session databases, account/token files, uploads, or decryption."
    }
    (stage/"capture_manifest.json").write_text(json.dumps(info, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
    archive = outdir / (name + ".zip")
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, compresslevel=4) as z:
        for f in stage.rglob("*"):
            if f.is_file(): z.write(f, f.relative_to(stage).as_posix())
    return archive

def main():
    p = argparse.ArgumentParser(description="Auto-detect Douyin mini-app/game activity and save changed cache files.")
    p.add_argument("--interval", type=float, default=3)
    p.add_argument("--idle-seconds", type=float, default=18)
    p.add_argument("--max-depth", type=int, default=7)
    p.add_argument("--max-file-mb", type=int, default=80)
    p.add_argument("--max-total-mb", type=int, default=250)
    p.add_argument("--max-files", type=int, default=3000)
    a = p.parse_args()
    try:
        if su("id -u", 8).strip() != "0": raise RuntimeError("Root UID is not 0")
    except Exception as e:
        print(f"[ERROR] Give Termux Root permission in KernelSU/Magisk first: {e}", file=sys.stderr)
        return 2
    home = Path.home()
    downloads = home/"storage"/"downloads"
    outdir = (downloads/"DouyinMiniGameScout") if downloads.is_dir() else (home/"DouyinMiniGameScout")
    outdir.mkdir(parents=True, exist_ok=True)
    print("[READY] Watcher started. Keep Termux open, then open and play a Douyin mini-game.")
    print(f"[SAVE] ZIP files: {outdir}")
    print("[PRIVACY] Local only; nothing is uploaded. Ctrl+C stops the watcher.")
    dirs = find_dirs()
    print(f"[INFO] Candidate cache directories: {len(dirs)}")
    for x in dirs[:12]: print("  -", x)
    old, active_session, changed = snapshot(dirs, a.max_depth), False, {}
    last_active, started, last_scan, activity, processes = 0.0, "", time.monotonic(), "", ""
    try:
        while True:
            now = time.monotonic()
            try: active, activity, processes = foreground()
            except Exception as e: active, activity, processes = False, "probe-error: "+str(e), ""
            if now-last_scan > 30:
                dirs = sorted(set(dirs).union(find_dirs()))[:100]
                last_scan = now
            cur = snapshot(dirs, a.max_depth)
            delta = {x:v for x,v in cur.items() if x not in old or old[x] != v}
            if active:
                last_active = now
                if not active_session:
                    active_session, started, changed = True, datetime.now().astimezone().isoformat(timespec="seconds"), {}
                    # Include recent files in explicitly named mini-app/game package folders on warm launches.
                    cutoff = int(time.time()) - 30 * 86400
                    for path, meta in cur.items():
                        if meta[1] >= cutoff and re.search(r"miniapp|minigame|game|bundle|package", path, re.I):
                            changed[path] = meta
                    print("[DETECTED] Douyin mini-app/game runtime detected:", started)
                changed.update(delta)
                if delta: print(f"[CAPTURE] {len(delta)} files changed; total candidates {len(changed)}")
            elif active_session and now-last_active >= a.idle_seconds:
                print(f"[FINALIZE] Collecting {len(changed)} changed files...")
                archive = pack(changed, outdir, activity, processes, started, a)
                print("[DONE] " + str(archive) if archive else "[WARN] No eligible cache changes found; warm cache or this Douyin build may use an unrecognized path/activity.")
                active_session, changed = False, {}
            old = cur
            time.sleep(a.interval)
    except KeyboardInterrupt:
        if active_session and changed:
            archive = pack(changed, outdir, activity, processes, started, a)
            if archive: print("[DONE]", archive)
        print("[STOP] Watcher stopped.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
