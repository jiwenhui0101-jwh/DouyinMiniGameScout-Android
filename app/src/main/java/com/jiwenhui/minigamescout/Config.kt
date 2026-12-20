package com.jiwenhui.minigamescout

object Config {
    const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    const val COURIER_GAME_APPID = "tt424134fcdd75c0ea02"
    const val BASE = "/data/user/0/" + DOUYIN_PKG
    const val BDP_DIR = BASE + "/files/bdp"
    const val LAUNCH_DIR = BDP_DIR + "/launchcache"
    const val OUT_BASE = "/sdcard/Download/DouyinMiniGameCache"
    const val POLL_MS = 3_000L
    const val DEBOUNCE_MS = 2_000L
    const val CMD_TIMEOUT_MS = 15_000L
    const val EXPORT_TIMEOUT_MS = 90_000L
    const val DATA_SCAN_TIMEOUT_MS = 20_000L
    const val NOTIFICATION_CHANNEL_ID = "douyin_minigame_monitor"
    const val NOTIFICATION_ID = 4107
    const val APPID_PATTERN = "^[A-Za-z0-9_]{1,64}$"
}
