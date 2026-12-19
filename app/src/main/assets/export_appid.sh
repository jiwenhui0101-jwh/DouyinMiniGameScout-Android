#!/system/bin/sh

APPID="$1"
MTIME="$2"
BASE="/data/user/0/com.ss.android.ugc.aweme"
FILES="$BASE/files"

case "$APPID" in
    ""|*[!A-Za-z0-9_]*)
        printf 'ERROR|invalid AppID parameter\n'
        exit 2
        ;;
esac

case "$MTIME" in
    ""|*[!0-9]*)
        printf 'ERROR|invalid source mtime parameter\n'
        exit 2
        ;;
esac

LAUNCH="$FILES/bdp/launchcache/appid_$APPID"
if [ ! -d "$LAUNCH" ]; then
    printf 'ERROR|launchcache source missing: %s\n' "$LAUNCH"
    exit 3
fi

# Match MonitorService's snapshot algorithm and refuse to copy a moving cache.
source_mtime() {
    find "$1" -maxdepth 5 -print 2>/dev/null |
    while IFS= read -r entry; do
        stat -c %Y "$entry" 2>/dev/null
    done |
    awk 'BEGIN { m=0 } $1 > m { m=$1 } END { print m }'
}

START_MTIME="$(source_mtime "$LAUNCH")"
if [ -z "$START_MTIME" ] || [ "$START_MTIME" -le 0 ]; then
    printf 'ERROR|cannot determine source mtime: %s\n' "$LAUNCH"
    exit 4
fi
if [ "$START_MTIME" != "$MTIME" ]; then
    printf 'ERROR|source changed before export: expected=%s actual=%s\n' "$MTIME" "$START_MTIME"
    exit 5
fi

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
printf 'SOURCE_MTIME|%s\n' "$START_MTIME"
COPY_ROOTS="$OUT/_sources"
mkdir -p "$COPY_ROOTS" 2>>"$OUT/_copy.err" || {
    printf 'ERROR|cannot create source container directory\n'
    exit 21
}

copy_named() {
    label="$1"
    source_path="$2"
    if [ -e "$source_path" ]; then
        printf 'PATH|%s|1\n' "$source_path"
        target_dir="$COPY_ROOTS/$label"
        mkdir -p "$target_dir" 2>>"$OUT/_copy.err" || return 1
        cp -a "$source_path" "$target_dir/" 2>>"$OUT/_copy.err" || return 1
        target_path="$target_dir/$(basename "$source_path")"
        [ -e "$target_path" ] || return 1
    else
        printf 'PATH|%s|0\n' "$source_path"
    fi
}

copy_named "launchcache" "$LAUNCH" || printf 'ERROR|launchcache copy failed: %s\n' "$LAUNCH"
copy_named "stark_unity" "$FILES/StarkContainer/Unity/$APPID" || printf 'ERROR|Unity copy failed: %s\n' "$FILES/StarkContainer/Unity/$APPID"
copy_named "bdp_sandbox" "$FILES/bdp/sandbox/user/$APPID" || printf 'ERROR|sandbox copy failed: %s\n' "$FILES/bdp/sandbox/user/$APPID"

# Search only app-specific runtime/cache roots. Never inspect the whole app data tree.
for search_root in "$FILES/bdp" "$FILES/StarkContainer"; do
    [ -d "$search_root" ] || continue
    list_file="$OUT/.find-list"
    : > "$list_file"
    find "$search_root" -maxdepth 8 -iname "*$APPID*" -print > "$list_file" 2>>"$OUT/_find.err"
    find_status=$?
    if [ "$find_status" -ne 0 ]; then
        printf 'ERROR|find failed under %s (exit=%s)\n' "$search_root" "$find_status"
    fi

    while IFS= read -r path; do
        case "$path" in
            "$OUT"*) continue ;;
            */shared_prefs/*|*/databases/*|*Cookie*|*cookie*|*token*|*Token*|*account*|*Account*|*session*|*Session*|*.db|*.sqlite|*.sqlite3|*.wal|*.shm|*.log|*.xml)
                continue
                ;;
        esac

        relative="$(printf '%s' "$path" | sed "s#^$FILES/##")"
        destination="$COPY_ROOTS/matched/$relative"
        if [ -d "$path" ]; then
            mkdir -p "$destination" 2>>"$OUT/_copy.err" &&
                cp -a "$path/." "$destination/" 2>>"$OUT/_copy.err" || {
                    printf 'ERROR|matched directory copy failed: %s\n' "$path"
                }
        elif [ -f "$path" ]; then
            mkdir -p "$(dirname "$destination")" 2>>"$OUT/_copy.err" &&
                cp -a "$path" "$destination" 2>>"$OUT/_copy.err" || {
                    printf 'ERROR|matched file copy failed: %s\n' "$path"
                }
        fi
        printf 'FIND|%s\n' "$path"
    done < "$list_file"
    rm -f "$list_file"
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

END_MTIME="$(source_mtime "$LAUNCH")"
if [ "$END_MTIME" != "$START_MTIME" ]; then
    printf 'ERROR|source changed during export: before=%s after=%s\n' "$START_MTIME" "$END_MTIME"
fi

if [ -s "$OUT/_copy.err" ] || [ -s "$OUT/_find.err" ] || [ "$END_MTIME" != "$START_MTIME" ]; then
    printf 'ERROR|export is incomplete; inspect _copy.err and _find.err\n'
    exit 22
fi

printf 'DONE|%s\n' "$OUT"
exit 0
