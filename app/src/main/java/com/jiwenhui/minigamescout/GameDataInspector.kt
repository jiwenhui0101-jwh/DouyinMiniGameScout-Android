package com.jiwenhui.minigamescout

data class GameDataSnapshot(
    val files: Map<String, String>,
    val roots: List<String>,
    val missingRoots: List<String>
)

/**
 * Read-only metadata watcher for the user's selected Douyin mini-game.
 *
 * It never opens or copies file contents. It reports only candidate paths,
 * modification time, size and ctime so a later manual review can identify
 * which storage backend changes while the user performs an in-game action.
 */
object GameDataInspector {
    fun snapshot(): GameDataSnapshot? {
        val script = """
APPID=${RootShell.shellQuote(Config.COURIER_GAME_APPID)}
BASE=${RootShell.shellQuote(Config.BASE)}
FILES="${'$'}BASE/files"

scan_root() {
    ROOT="${'$'}1"
    DEPTH="${'$'}2"
    MODE="${'$'}3"

    if [ ! -d "${'$'}ROOT" ]; then
        printf 'MISSING|%s\n' "${'$'}ROOT"
        return
    fi
    printf 'ROOT|%s\n' "${'$'}ROOT"

    {
        if [ "${'$'}MODE" = "db" ]; then
            find "${'$'}ROOT" -maxdepth "${'$'}DEPTH" -type f \( -iname '*.db' -o -iname '*.sqlite' -o -iname '*.sqlite3' -o -iname '*.wal' -o -iname '*.shm' \) 2>/dev/null
        elif [ "${'$'}MODE" = "prefs" ]; then
            find "${'$'}ROOT" -maxdepth "${'$'}DEPTH" -type f -iname '*.xml' 2>/dev/null
        else
            find "${'$'}ROOT" -maxdepth "${'$'}DEPTH" -type f 2>/dev/null
        fi
    } | head -n 120 | while IFS= read -r FILE; do
        LOWER="$(basename "${'$'}FILE" | tr '[:upper:]' '[:lower:]')"
        case "${'$'}LOWER" in
            *cookie*|*token*|*login*|*account*|*session*|*password*|*credential*|*auth*)
                continue
                ;;
        esac
        STAMP="$(stat -c '%Y|%s|%Z' "${'$'}FILE" 2>/dev/null)" || continue
        [ -n "${'$'}STAMP" ] || continue
        printf 'FILE|%s|%s\n' "${'$'}FILE" "${'$'}STAMP"
    done
}

# AppID-specific sandbox and engine data.
scan_root "${'$'}FILES/bdp/sandbox/user/${'$'}APPID" 5 all
scan_root "${'$'}FILES/StarkContainer/Unity/${'$'}APPID" 5 all

# Common WebView persistence stores used by embedded mini-app runtimes.
scan_root "${'$'}BASE/app_webview/Default/Local Storage/leveldb" 3 all
scan_root "${'$'}BASE/app_webview/Default/IndexedDB" 5 all
scan_root "${'$'}FILES/app_webview/Default/Local Storage/leveldb" 3 all
scan_root "${'$'}FILES/app_webview/Default/IndexedDB" 5 all

# Only enumerate metadata for SQLite and preference files; never read values.
scan_root "${'$'}BASE/databases" 1 db
scan_root "${'$'}BASE/shared_prefs" 1 prefs

# Discover additional BDP directories whose names contain this exact AppID.
if [ -d "${'$'}FILES/bdp" ]; then
    find "${'$'}FILES/bdp" -maxdepth 7 -type d -iname "*${'$'}APPID*" 2>/dev/null | head -n 25 |
    while IFS= read -r MATCH; do
        case "${'$'}MATCH" in
            */launchcache/*|*/cookie/*|*/cookies/*|"${'$'}FILES/bdp/sandbox/user/${'$'}APPID")
                continue
                ;;
        esac
        scan_root "${'$'}MATCH" 4 all
    done
fi
""".trimIndent()

        val result = RootShell.runScript(
            script,
            emptyList(),
            Config.DATA_SCAN_TIMEOUT_MS,
            requireDouyinBdp = true
        )
        if (!result.success) {
            Logger.log(
                "本地数据元信息扫描失败：exit=${result.exitCode}, timedOut=${result.timedOut}, " +
                    "stdout=${result.stdout.trim().take(500)}, stderr=${result.stderr.trim().take(500)}"
            )
            return null
        }

        val files = LinkedHashMap<String, String>()
        val roots = LinkedHashSet<String>()
        val missing = LinkedHashSet<String>()
        result.stdout.lineSequence().forEach { line ->
            when {
                line.startsWith("ROOT|") -> roots += line.removePrefix("ROOT|")
                line.startsWith("MISSING|") -> missing += line.removePrefix("MISSING|")
                line.startsWith("FILE|") -> {
                    val parts = line.split('|', limit = 5)
                    if (parts.size == 5 && parts[1].isNotBlank()) {
                        files[parts[1]] = parts.drop(2).joinToString("|")
                    }
                }
            }
        }
        return GameDataSnapshot(files, roots.toList(), missing.toList())
    }
}
