#!/system/bin/sh

APPID="$1"
MTIME="$2"
BASE="/data/user/0/com.ss.android.ugc.aweme"
FILES="$BASE/files"

case "$APPID" in
    ""|*[!A-Za-z0-9_]*)
        printf 'ERROR|invalid AppID parameter\\n'
        exit 2
        ;;
esac

LAUNCH="$FILES/bdp/launchcache/appid_$APPID"
if [ ! -d "$LAUNCH" ]; then
    printf 'ERROR|launchcache source missing: %s\\n' "$LAUNCH"
    exit 3
fi

OUT=""
for download_dir in /sdcard/Download /storage/emulated/0/Download /data/media/0/Download; do
    export_root="$download_dir/DouyinMiniGameCache"
    mkdir -p "$export_root" 2>/dev/null || continue
    [ -d "$export_root" ] && [ -w "$export_root" ] || continue
    epoch="$(date +%s)"
    while [ -e "$export_root/${APPID}_${epoch}" ]; do
        epoch=$((epoch + 1))
    done
    candidate="$export_root/${APPID}_${epoch}"
    if mkdir "$candidate" 2>/dev/null; then
        OUT="$candidate"
        break
    fi
done

if [ -z "$OUT" ]; then
    printf 'ERROR|cannot create output directory in all fallback locations\\n'
    exit 20
fi

printf 'OUTPUT|%s\\n' "$OUT"
printf 'SOURCE_MTIME|%s\\n' "$MTIME"
ERROR_COUNT=0
COPY_ROOTS="$OUT/_sources"

copy_named() {
    label="$1"
    source_path="$2"
    if [ -e "$source_path" ]; then
        printf 'PATH|%s|1\\n' "$source_path"
        mkdir -p "$COPY_ROOTS/$label" 2>>"$OUT/_copy.err"
        cp -a "$source_path" "$COPY_ROOTS/$label/" 2>>"$OUT/_copy.err" || {
            printf 'ERROR|copy failed: %s\\n' "$source_path"
            ERROR_COUNT=$((ERROR_COUNT + 1))
        }
    else
        printf 'PATH|%s|0\\n' "$source_path"
    fi
}

copy_named "launchcache" "$LAUNCH"
copy_named "stark_unity" "$FILES/StarkContainer/Unity/$APPID"
copy_named "bdp_sandbox" "$FILES/bdp/sandbox/user/$APPID"

# Search only the app-specific runtime/cache roots, never the whole app data tree.
# Preserve relative paths to avoid basename collisions and keep user/account data out.
for search_root in "$FILES/bdp" "$FILES/StarkContainer"; do
    [ -d "$search_root" ] || continue
    find "$search_root" -maxdepth 8 -iname "*$APPID*" -print 2>>"$OUT/_find.err" |
    while IFS= read -r path; do
        case "$path" in
            "$OUT"*) continue ;;
            */shared_prefs/*|*/databases/*|*Cookie*|*cookie*|*token*|*Token*|*account*|*Account*|*session*|*Session*|*.db|*.sqlite|*.sqlite3|*.wal|*.shm|*.log|*.xml)
                continue
                ;;
        esac
        relative="${path#"$FILES/"}"
        destination="$COPY_ROOTS/matched/$relative"
        if [ -d "$path" ]; then
            mkdir -p "$destination" 2>>"$OUT/_copy.err"
            cp -a "$path/." "$destination/" 2>>"$OUT/_copy.err" || printf 'ERROR|matched directory copy failed: %s\\n' "$path"
        elif [ -f "$path" ]; then
            mkdir -p "$(dirname "$destination")" 2>>"$OUT/_copy.err"
            cp -a "$path" "$destination" 2>>"$OUT/_copy.err" || printf 'ERROR|matched file copy failed: %s\\n' "$path"
        fi
        printf 'FIND|%s\\n' "$path"
    done
done

chmod -R a+rX "$OUT" 2>>"$OUT/_copy.err" || true

if [ -s "$OUT/_copy.err" ]; then
    while IFS= read -r error_line; do
        printf 'COPYERR|%s\\n' "$error_line"
    done < "$OUT/_copy.err"
fi
if [ -s "$OUT/_find.err" ]; then
    while IFS= read -r error_line; do
        printf 'FINDERR|%s\\n' "$error_line"
    done < "$OUT/_find.err"
fi

printf 'DONE|%s\\n' "$OUT"
if [ -s "$OUT/_copy.err" ]; then
    exit 21
fi
exit 0
