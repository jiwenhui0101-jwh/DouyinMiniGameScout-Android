#!/system/bin/sh

APPID="$1"
MTIME="$2"
BASE="/data/user/0/com.ss.android.ugc.aweme"

case "$APPID" in
    ""|*[!A-Za-z0-9_]*)
        printf 'ERROR|invalid AppID parameter\n'
        exit 2
        ;;
esac

OUT=""
for download_dir in /sdcard/Download /storage/emulated/0/Download /data/media/0/Download; do
    export_root="$download_dir/DouyinMiniGameCache"
    mkdir -p "$export_root" 2>/dev/null || continue
    [ -d "$export_root" ] && [ -w "$export_root" ] || continue

    epoch="$(date +%s)"
    while [ -e "$export_root/$APPID"_"$epoch" ]; do
        epoch=$((epoch + 1))
    done
    candidate="$export_root/$APPID"_"$epoch"
    if mkdir "$candidate" 2>/dev/null; then
        OUT="$candidate"
        break
    fi
done

if [ -z "$OUT" ]; then
    printf 'ERROR|cannot create output directory in all fallback locations\n'
    exit 20
fi

printf 'OUTPUT|%s\n' "$OUT"
printf 'SOURCE_MTIME|%s\n' "$MTIME"

copy_path() {
    label="$1"
    source_path="$2"
    if [ -e "$source_path" ]; then
        printf 'PATH|%s|1\n' "$source_path"
        cp -a "$source_path" "$OUT/" 2>>"$OUT/_copy.err" || printf 'ERROR|copy failed: %s\n' "$source_path"
    else
        printf 'PATH|%s|0\n' "$source_path"
    fi
}

copy_path "launchcache" "$BASE/files/bdp/launchcache/appid_$APPID"
copy_path "unity" "$BASE/files/StarkContainer/Unity/$APPID"
copy_path "sandbox" "$BASE/files/bdp/sandbox/user/$APPID"

prefs_found=0
for prefs in "$BASE"/shared_prefs/_uc_"$APPID"*playerprefs.xml; do
    [ -e "$prefs" ] || continue
    prefs_found=1
    copy_path "playerprefs" "$prefs"
done
if [ "$prefs_found" -eq 0 ]; then
    printf 'PATH|%s|0\n' "$BASE/shared_prefs/_uc_"$APPID"*playerprefs.xml"
fi

find "$BASE" -maxdepth 6 -iname "*$APPID*" -print 2>"$OUT/_find.err" |
while IFS= read -r path; do
    case "$path" in
        "$OUT"*) continue ;;
        */shared_prefs/*|*/databases/*|*Cookie*|*cookie*|*token*|*Token*|*account*|*Account*|*session*|*Session*|*.db|*.sqlite|*.sqlite3|*.wal|*.shm|*.log)
            continue
            ;;
    esac
    printf 'FIND|%s\n' "$path"
    cp -a "$path" "$OUT/" 2>>"$OUT/_copy.err" || printf 'ERROR|find-copy failed: %s\n' "$path"
done

chmod -R a+rX "$OUT" 2>>"$OUT/_copy.err" || true

if [ -s "$OUT/_copy.err" ]; then
    while IFS= read -r error_line; do
        printf 'COPYERR|%s\n' "$error_line"
    done < "$OUT/_copy.err"
fi
if [ -s "$OUT/_find.err" ]; then
    while IFS= read -r error_line; do
        printf 'FINDERR|%s\n' "$error_line"
    done < "$OUT/_find.err"
fi

printf 'DONE|%s\n' "$OUT"
exit 0
