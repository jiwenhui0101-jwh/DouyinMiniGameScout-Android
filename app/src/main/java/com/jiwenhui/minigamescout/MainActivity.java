package com.jiwenhui.minigamescout;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {
    private static final String PACKAGE_NAME = "com.ss.android.ugc.aweme";
    private static final String APP_ROOT = "/data/user/0/" + PACKAGE_NAME;
    private static final String EXTERNAL_ROOT = "/storage/emulated/0/Android/data/" + PACKAGE_NAME + "/files";
    private static final int MAX_CANDIDATE_DIRS = 100;
    private static final int MAX_SNAPSHOT_FILES = 12000;
    private static final int MAX_CAPTURE_FILES = 1000;
    private static final long MAX_FILE_BYTES = 80L * 1024L * 1024L;
    private static final long MAX_CAPTURE_BYTES = 250L * 1024L * 1024L;
    private static final long POLL_MS = 3000L;
    private static final long IDLE_FINALIZE_MS = 18000L;

    private static final String[] DIR_HINTS = {
            "cache", "miniapp", "minigame", "mini_app", "mini_game", "game", "bundle", "package", "resource", "download", "webview"
    };
    private static final String[] WARM_CACHE_HINTS = {
            "miniapp", "minigame", "mini_app", "mini_game", "game", "bundle", "package",
            "webview", "cache", "download", "resource"
    };
    private static final String[] BLOCKED_PARTS = {
            "shared_prefs", "sharedpreferences", "cookie", "login", "account", "auth",
            "token", "credential", "keystore", "keychain", "payment", "wallet", "billing",
            "identity", "session", "indexeddb", "local storage", "web data", "history",
            "analytics", "crash", "metrics", "trace", "password"
    };
    private static final Pattern MINI_RUNTIME = Pattern.compile(
            "mini.?app|mini.?game|micro.?app|mainprocessproxyactivity|miniprogram",
            Pattern.CASE_INSENSITIVE
    );

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private TextView logView;
    private Button diagnosticButton;
    private final StringBuilder logBuffer = new StringBuilder();
    private volatile boolean diagnosticRunning = false;
    private volatile int lastCandidateDirCount = 0;
    private volatile int lastSnapshotCount = 0;
    private volatile int lastDeltaCount = 0;
    private volatile int lastWarmCacheCount = 0;
    private volatile boolean lastDetectedRuntime = false;
    private volatile String lastRuntimeActivity = "";
    private volatile String lastRuntimeProcesses = "";
    private Button startButton;
    private Button stopButton;
    private volatile boolean running = false;
    private volatile boolean exportRequested = false;
    private volatile boolean forceCaptureMode = false;
    private Thread monitorThread;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        appendLog("DouyinMiniGameScout 0.3.1 已启动。");
        appendLog("工作方式：先点“开始自动捕获”，再切到抖音打开小游戏。");
        appendLog("仅在本机读取 Root 可访问的候选缓存目录；不会联网上传。");
        appendLog("提示：首次点击开始时，KernelSU 会弹出 Root 授权，请选择允许。");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(16));
        root.setBackgroundColor(0xFFF4F6FA);

        TextView title = new TextView(this);
        title.setText("小游戏资源捕获");
        title.setTextColor(0xFF172033);
        title.setTextSize(25);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(0, dp(4), 0, dp(6));
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView intro = new TextView(this);
        intro.setText("自动探测抖音小游戏运行状态，监视相关缓存变化，并导出 ZIP。需要设备已 Root。");
        intro.setTextColor(0xFF536176);
        intro.setTextSize(14);
        intro.setPadding(0, 0, 0, dp(12));
        root.addView(intro, new LinearLayout.LayoutParams(-1, -2));

        statusView = new TextView(this);
        statusView.setText("状态：尚未开始");
        statusView.setTextColor(0xFF174A83);
        statusView.setTextSize(15);
        statusView.setPadding(dp(12), dp(12), dp(12), dp(12));
        statusView.setBackgroundColor(0xFFE5EEF9);
        root.addView(statusView, new LinearLayout.LayoutParams(-1, -2));

        startButton = new Button(this);
        startButton.setText("开始自动捕获");
        root.addView(startButton, new LinearLayout.LayoutParams(-1, -2));

        stopButton = new Button(this);
        stopButton.setText("结束并导出当前捕获");
        stopButton.setEnabled(false);
        root.addView(stopButton, new LinearLayout.LayoutParams(-1, -2));

        Button manualButton = new Button(this);
        manualButton.setText("手动模式（自动识别失败时使用）");
        root.addView(manualButton, new LinearLayout.LayoutParams(-1, -2));

        Button rootButton = new Button(this);
        rootButton.setText("检查 Root 授权");
        root.addView(rootButton, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout utilityRow = new LinearLayout(this);
        utilityRow.setOrientation(LinearLayout.HORIZONTAL);
        Button copyLogsButton = new Button(this);
        copyLogsButton.setText("一键复制运行日志");
        diagnosticButton = new Button(this);
        diagnosticButton.setText("一键诊断环境");
        LinearLayout.LayoutParams utilityParams = new LinearLayout.LayoutParams(0, -2, 1f);
        utilityParams.setMargins(0, 0, dp(6), 0);
        utilityRow.addView(copyLogsButton, utilityParams);
        LinearLayout.LayoutParams diagnosticParams = new LinearLayout.LayoutParams(0, -2, 1f);
        diagnosticParams.setMargins(dp(6), 0, 0, 0);
        utilityRow.addView(diagnosticButton, diagnosticParams);
        root.addView(utilityRow, new LinearLayout.LayoutParams(-1, -2));

        TextView note = new TextView(this);
        note.setText("导出位置：手机 Download/DouyinMiniGameScout\\n建议先启动监测，再进入小游戏并正常游玩。不同抖音版本的缓存布局可能不同，未命中时会在日志中提示。");
        note.setTextColor(0xFF68758A);
        note.setTextSize(12);
        note.setPadding(0, dp(8), 0, dp(8));
        root.addView(note, new LinearLayout.LayoutParams(-1, -2));

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志");
        logTitle.setTextColor(0xFF172033);
        logTitle.setTextSize(16);
        logTitle.setPadding(0, dp(6), 0, dp(5));
        root.addView(logTitle, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        logView = new TextView(this);
        logView.setTextColor(0xFF263247);
        logView.setTextSize(12);
        logView.setPadding(dp(12), dp(10), dp(12), dp(10));
        logView.setBackgroundColor(0xFFFFFFFF);
        scroll.addView(logView);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(scroll, scrollParams);

        setContentView(root);

        startButton.setOnClickListener(v -> startMonitoring());
        manualButton.setOnClickListener(v -> beginManualCapture());
        stopButton.setOnClickListener(v -> stopAndExport());
        rootButton.setOnClickListener(v -> checkRootButton());
        copyLogsButton.setOnClickListener(v -> copyLogsToClipboard());
        diagnosticButton.setOnClickListener(v -> runDiagnostics());
    }

    private void checkRootButton() {
        new Thread(() -> {
            try {
                String id = runRoot("id -u", 12).trim();
                if (!"0".equals(id)) throw new Exception("Root UID 不是 0，当前返回：" + id);
                appendLog("Root 授权正常（UID 0）。");
                toast("Root 授权正常");
            } catch (Exception e) {
                appendLog("Root 检查失败：" + safeMessage(e));
                toast("未获得 Root，请检查 KernelSU 授权");
            }
        }, "root-check").start();
    }

    private void copyLogsToClipboard() {
        String all;
        synchronized (logBuffer) {
            all = logBuffer.toString();
        }
        if (all.trim().isEmpty()) {
            toast("当前没有运行日志");
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) {
            appendLog("复制日志失败：系统剪贴板服务不可用。");
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("DouyinMiniGameScout 运行日志", all));
        toast("完整运行日志已复制，可以直接粘贴发送");
    }

    private void runDiagnostics() {
        if (diagnosticRunning) return;
        diagnosticRunning = true;
        if (diagnosticButton != null) diagnosticButton.setEnabled(false);
        new Thread(() -> {
            appendLog("========== 一键诊断开始 ==========");
            try {
                String uid = runRoot("id -u", 12).trim();
                appendLog("诊断 Root UID：" + uid + ("0".equals(uid) ? "（正常）" : "（异常）"));

                String rootsCommand = "for root in " + quote(APP_ROOT) + " " + quote(EXTERNAL_ROOT) +
                        "; do if [ -d \"$root\" ]; then echo \"ROOT_OK:$root\"; " +
                        "else echo \"ROOT_MISSING:$root\"; fi; done; " +
                        "for root in " + quote(APP_ROOT) + " " + quote(EXTERNAL_ROOT) +
                        "; do if [ -d \"$root\" ]; then find \"$root\" -maxdepth 3 -type d 2>/dev/null; fi; done";
                String rootInfo = runRoot(rootsCommand, 30);
                int shownDirs = 0;
                for (String line : rootInfo.split("\\n")) {
                    String item = line.trim();
                    if (item.isEmpty()) continue;
                    if (item.startsWith("ROOT_")) {
                        appendLog("诊断 " + item);
                    } else if (!isBlocked(item) && shownDirs < 24) {
                        appendLog("应用目录结构：" + item);
                        shownDirs++;
                    }
                }

                List<String> dirs = findCandidateDirs();
                lastCandidateDirCount = dirs.size();
                appendLog("诊断候选目录数：" + dirs.size());
                for (String dir : dirs) appendLog("诊断候选目录：" + dir);

                Map<String, Stamp> files = snapshot(dirs);
                lastSnapshotCount = files.size();
                long recentCutoff = System.currentTimeMillis() / 1000L - TimeUnit.DAYS.toSeconds(90);
                int recentCount = 0;
                int warmMatchCount = 0;
                Map<String, Integer> extensions = new LinkedHashMap<>();
                List<Map.Entry<String, Stamp>> recentFiles = new ArrayList<>();
                for (Map.Entry<String, Stamp> entry : files.entrySet()) {
                    String lower = entry.getKey().toLowerCase(Locale.ROOT);
                    if (entry.getValue().mtime >= recentCutoff) {
                        recentCount++;
                        recentFiles.add(entry);
                    }
                    if (containsAny(lower, WARM_CACHE_HINTS)) warmMatchCount++;
                    String name = lower.substring(lower.lastIndexOf('/') + 1);
                    int dot = name.lastIndexOf('.');
                    String ext = dot >= 0 ? name.substring(dot) : "[无扩展名]";
                    Integer count = extensions.get(ext);
                    extensions.put(ext, count == null ? 1 : count + 1);
                }
                lastWarmCacheCount = warmMatchCount;
                appendLog("诊断扫描统计：目录=" + dirs.size() + "，可读取文件=" + files.size() +
                        "，最近90天修改=" + recentCount + "，路径命中缓存/小游戏关键词=" + warmMatchCount +
                        "。（扫描上限 " + MAX_SNAPSHOT_FILES + " 个文件，单文件上限 " +
                        readableBytes(MAX_FILE_BYTES) + "）");

                for (String dir : dirs) {
                    int count = 0;
                    int recent = 0;
                    for (Map.Entry<String, Stamp> entry : files.entrySet()) {
                        if (entry.getKey().startsWith(dir + "/")) {
                            count++;
                            if (entry.getValue().mtime >= recentCutoff) recent++;
                        }
                    }
                    appendLog("目录统计：" + dir + " | 文件=" + count + " | 最近90天=" + recent);
                }

                Collections.sort(recentFiles, (a, b) -> Long.compare(b.getValue().mtime, a.getValue().mtime));
                for (int i = 0; i < Math.min(10, recentFiles.size()); i++) {
                    Map.Entry<String, Stamp> entry = recentFiles.get(i);
                    appendLog("近期文件样本：" + readableBytes(entry.getValue().size) + " | " +
                            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(entry.getValue().mtime * 1000L)) +
                            " | " + entry.getKey());
                }

                List<Map.Entry<String, Integer>> extList = new ArrayList<>(extensions.entrySet());
                Collections.sort(extList, (a, b) -> Integer.compare(b.getValue(), a.getValue()));
                StringBuilder extSummary = new StringBuilder();
                for (int i = 0; i < Math.min(8, extList.size()); i++) {
                    if (i > 0) extSummary.append(", ");
                    extSummary.append(extList.get(i).getKey()).append("=").append(extList.get(i).getValue());
                }
                appendLog("文件类型分布：" + (extSummary.length() == 0 ? "无可读取文件" : extSummary.toString()));

                Detection detection = detectMiniGame();
                appendLog("诊断当前小游戏识别：" + (detection.active ? "检测到运行特征" : "当前未检测到运行特征"));
                if (!detection.activity.isEmpty()) appendLog("诊断 Activity：" + limitText(detection.activity, 600));
                if (!detection.processes.isEmpty()) appendLog("诊断进程：" + limitText(detection.processes, 600));
                appendLog("监测器最近状态：识别=" + lastDetectedRuntime + "，候选目录=" +
                        lastCandidateDirCount + "，扫描文件=" + lastSnapshotCount +
                        "，最近一次变化=" + lastDeltaCount + "，近期缓存候选=" + lastWarmCacheCount);

                if (dirs.isEmpty()) {
                    appendLog("诊断结论：没有找到名称符合筛选条件的候选缓存目录。下一步需根据应用目录结构扩展目录规则。");
                } else if (files.isEmpty()) {
                    appendLog("诊断结论：候选目录存在，但没有扫描到符合当前过滤条件的普通文件；请重点检查目录深度、访问权限和文件类型过滤。");
                } else if (recentCount == 0 && lastDeltaCount == 0) {
                    appendLog("诊断结论：找到了文件，但没有近期修改记录或实时变化；可能扫描到的是静态缓存目录，而小游戏资源在其他位置。");
                } else if (warmMatchCount == 0 && lastDeltaCount == 0) {
                    appendLog("诊断结论：存在文件，但路径没有命中小游戏/WebView/Cache/Download 关键词，当前捕获规则可能没有覆盖实际资源目录。");
                } else {
                    appendLog("诊断结论：扫描目录中存在可疑缓存文件；请结合文件样本、运行识别和导出统计继续定位。");
                }
            } catch (Exception e) {
                appendLog("一键诊断失败：" + safeMessage(e));
            } finally {
                appendLog("========== 一键诊断结束 ==========");
                diagnosticRunning = false;
                mainHandler.post(() -> {
                    if (diagnosticButton != null) diagnosticButton.setEnabled(true);
                });
            }
        }, "MiniGameScout-Diagnostic").start();
    }

    private int addRecentCandidates(Map<String, Stamp> target, Map<String, Stamp> current) {
        long cutoff = System.currentTimeMillis() / 1000L - TimeUnit.DAYS.toSeconds(90);
        int added = 0;
        for (Map.Entry<String, Stamp> entry : current.entrySet()) {
            String path = entry.getKey().toLowerCase(Locale.ROOT);
            if (entry.getValue().mtime >= cutoff && containsAny(path, WARM_CACHE_HINTS) &&
                    !isBlocked(path) && !target.containsKey(entry.getKey())) {
                target.put(entry.getKey(), entry.getValue());
                added++;
            }
        }
        return added;
    }

    private static String limitText(String value, int max) {
        if (value == null) return "";
        String normalized = value.replaceAll("\\s+", " ").trim();
        return normalized.length() <= max ? normalized : normalized.substring(0, max) + "…";
    }

    private void startMonitoring() {
        if (running) return;
        running = true;
        exportRequested = false;
        startButton.setEnabled(false);
        stopButton.setEnabled(true);
        setStatus("状态：正在检查 Root 并寻找缓存目录…");
        monitorThread = new Thread(this::monitorLoop, "MiniGameScout-Monitor");
        monitorThread.start();
    }

    private void beginManualCapture() {
        forceCaptureMode = true;
        if (!running) startMonitoring();
        appendLog("手动捕获模式已开启：监测到的候选缓存变化会在停止时导出。");
    }

    private void stopAndExport() {
        if (!running) return;
        exportRequested = true;
        running = false;
        stopButton.setEnabled(false);
        setStatus("状态：正在结束监测并整理文件…");
        appendLog("收到结束请求，准备打包当前会话。");
    }

    private void monitorLoop() {
        Map<String, Stamp> previous = new LinkedHashMap<>();
        Map<String, Stamp> changed = new LinkedHashMap<>();
        boolean sessionActive = false;
        long lastActive = 0L;
        long lastDirRefresh = 0L;
        String startedAt = "";
        String lastActivity = "";
        String lastProcesses = "";
        long lastHeartbeat = 0L;
        List<String> dirs = new ArrayList<>();

        try {
            String uid = runRoot("id -u", 12).trim();
            if (!"0".equals(uid)) throw new Exception("Root UID 不是 0。请在 KernelSU 中允许本应用。");

            dirs = findCandidateDirs();
            appendLog("发现候选缓存目录：" + dirs.size() + " 个。");
            for (int i = 0; i < Math.min(10, dirs.size()); i++) appendLog("目录：" + dirs.get(i));

            previous = snapshot(dirs);
            lastCandidateDirCount = dirs.size();
            lastSnapshotCount = previous.size();
            appendLog("基线扫描完成：当前索引 " + previous.size() + " 个文件。现在切换到抖音并打开小游戏。");
            if (previous.isEmpty()) appendLog("警告：基线扫描文件数为 0；请在诊断按钮中检查目录结构。");
            setStatus("状态：监测中｜等待识别小游戏");

            while (running || exportRequested) {
                long now = System.currentTimeMillis();
                if (now - lastDirRefresh > 30000L) {
                    List<String> newer = findCandidateDirs();
                    Set<String> merged = new LinkedHashSet<>(dirs);
                    merged.addAll(newer);
                    dirs = new ArrayList<>(merged);
                    if (dirs.size() > MAX_CANDIDATE_DIRS) dirs = dirs.subList(0, MAX_CANDIDATE_DIRS);
                    lastDirRefresh = now;
                }

                Detection detection = detectMiniGame();
                lastActivity = detection.activity;
                lastProcesses = detection.processes;
                lastDetectedRuntime = detection.active;
                lastRuntimeActivity = detection.activity;
                lastRuntimeProcesses = detection.processes;

                Map<String, Stamp> current = snapshot(dirs);
                Map<String, Stamp> delta = new LinkedHashMap<>();
                for (Map.Entry<String, Stamp> entry : current.entrySet()) {
                    Stamp old = previous.get(entry.getKey());
                    if (old == null || !old.equals(entry.getValue())) delta.put(entry.getKey(), entry.getValue());
                }
                lastCandidateDirCount = dirs.size();
                lastSnapshotCount = current.size();
                lastDeltaCount = delta.size();
                if (now - lastHeartbeat >= 15000L) {
                    appendLog("监测心跳：候选目录=" + dirs.size() + "，可读取文件=" + current.size() +
                            "，本轮变化=" + delta.size() + "，识别小游戏=" + detection.active +
                            "，手动模式=" + forceCaptureMode);
                    lastHeartbeat = now;
                }

                if (detection.active || forceCaptureMode) {
                    lastActive = now;
                    if (!sessionActive) {
                        sessionActive = true;
                        startedAt = nowIso();
                        changed.clear();
                        int warmCount = addRecentCandidates(changed, current);
                        lastWarmCacheCount = warmCount;
                        appendLog("近期缓存兜底：纳入最近90天内 Cache/Download/WebView/小游戏相关文件 " + warmCount + " 项。");
                        appendLog("已识别到抖音小游戏运行特征，开始记录缓存变化。");
                        setStatus("状态：已识别小游戏｜正在捕获");
                    }
                    changed.putAll(delta);
                    if (!delta.isEmpty()) appendLog("检测到缓存变化 " + delta.size() + " 项，当前候选 " + changed.size() + " 项。");
                } else if (sessionActive && now - lastActive >= IDLE_FINALIZE_MS) {
                    appendLog("小游戏运行特征消失，正在整理本轮捕获…");
                    exportCapture(changed, lastActivity, lastProcesses, startedAt);
                    sessionActive = false;
                    changed.clear();
                    setStatus("状态：监测中｜等待下一个小游戏");
                } else if (!sessionActive) {
                    setStatus("状态：监测中｜等待识别小游戏");
                }

                if (exportRequested) {
                    if (sessionActive || detection.active || forceCaptureMode) {
                        changed.putAll(delta);
                        if (changed.isEmpty()) {
                            int fallback = addRecentCandidates(changed, current);
                            lastWarmCacheCount = fallback;
                            if (fallback > 0) appendLog("停止时补充近期缓存候选：" + fallback + " 项。");
                        }
                    }
                    appendLog("停止前最终扫描：候选目录=" + dirs.size() + "，文件=" + current.size() +
                            "，本轮变化=" + delta.size() + "，累计候选=" + changed.size());
                    if (!changed.isEmpty()) exportCapture(changed, lastActivity, lastProcesses,
                            startedAt.isEmpty() ? nowIso() : startedAt);
                    else appendLog("当前会话没有可导出的文件。请点击“一键诊断环境”，定位候选目录和文件扫描问题。");
                    changed.clear();
                    sessionActive = false;
                    exportRequested = false;
                    break;
                }

                previous = current;
                try {
                    Thread.sleep(POLL_MS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            if (!changed.isEmpty()) {
                appendLog("监测停止，整理剩余捕获文件…");
                exportCapture(changed, lastActivity, lastProcesses,
                        startedAt.isEmpty() ? nowIso() : startedAt);
            }
        } catch (Exception e) {
            appendLog("监测错误：" + safeMessage(e));
            setStatus("状态：发生错误，请检查 Root 权限和日志");
        } finally {
            running = false;
            exportRequested = false;
            forceCaptureMode = false;
            mainHandler.post(() -> {
                startButton.setEnabled(true);
                stopButton.setEnabled(false);
                if (!statusView.getText().toString().contains("发生错误")) setStatus("状态：已停止");
            });
        }
    }

    private List<String> findCandidateDirs() throws Exception {
        StringBuilder cmd = new StringBuilder();
        cmd.append("for root in ").append(quote(APP_ROOT)).append(" ").append(quote(EXTERNAL_ROOT)).append("; do ");
        cmd.append("if [ -d \"$root\" ]; then find \"$root\" -maxdepth 6 -type d 2>/dev/null; fi; done; true");
        String output = runRoot(cmd.toString(), 45);
        Set<String> found = new LinkedHashSet<>();
        for (String raw : output.split("\\n")) {
            String dir = raw.trim();
            if (dir.isEmpty() || isBlocked(dir)) continue;
            String base = dir.substring(dir.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (containsAny(base, DIR_HINTS)) found.add(dir);
        }

        String[] known = {
                APP_ROOT + "/app_webview/Default/Cache",
                APP_ROOT + "/app_webview/Default/Code Cache",
                APP_ROOT + "/app_webview/Default/Service Worker/CacheStorage"
        };
        for (String path : known) {
            String check = "[ -d " + quote(path) + " ] && echo " + quote(path);
            try {
                String result = runRoot(check, 8).trim();
                if (!result.isEmpty() && !isBlocked(result)) found.add(result);
            } catch (Exception ignored) { }
        }

        List<String> sorted = new ArrayList<>(found);
        Collections.sort(sorted, Comparator.comparingInt(String::length));
        List<String> compact = new ArrayList<>();
        for (String path : sorted) {
            boolean covered = false;
            for (String parent : compact) {
                if (path.startsWith(parent + "/")) { covered = true; break; }
            }
            if (!covered) compact.add(path);
            if (compact.size() >= MAX_CANDIDATE_DIRS) break;
        }
        return compact;
    }

    private Map<String, Stamp> snapshot(List<String> dirs) throws Exception {
        Map<String, Stamp> result = new LinkedHashMap<>();
        if (dirs.isEmpty()) return result;

        StringBuilder cmd = new StringBuilder("(");
        for (String dir : dirs) {
            if (isBlocked(dir)) continue;
            cmd.append("find ").append(quote(dir)).append(" -maxdepth 7 -type f 2>/dev/null; ");
        }
        cmd.append(") | while IFS= read -r f; do ");
        cmd.append("case \"$f\" in *Cookie*|*cookie*|*'Login Data'*|*'Web Data'*|*History*|*Token*|*token*|*account*|*session*|*analytics*|*crash*|*metrics*|*trace*|*password*|*.db|*.sqlite|*.sqlite3|*.wal|*.shm|*.log) continue;; esac; ");
        cmd.append("meta=$(stat -c '%s %Y' \"$f\" 2>/dev/null) || continue; ");
        cmd.append("printf '%s\\t%s\\n' \"$f\" \"$meta\"; done");

        String output = runRoot(cmd.toString(), 70);
        for (String line : output.split("\\n")) {
            int tab = line.lastIndexOf('\t');
            if (tab <= 0) continue;
            String path = line.substring(0, tab).trim();
            if (path.isEmpty() || isBlocked(path)) continue;
            String[] values = line.substring(tab + 1).trim().split("\\s+");
            if (values.length < 2) continue;
            try {
                long size = Long.parseLong(values[0]);
                long mtime = Long.parseLong(values[1]);
                if (size < 0 || size > MAX_FILE_BYTES) continue;
                result.put(path, new Stamp(size, mtime));
                if (result.size() >= MAX_SNAPSHOT_FILES) break;
            } catch (NumberFormatException ignored) { }
        }
        return result;
    }

    private Detection detectMiniGame() throws Exception {
        String command = "dumpsys activity activities 2>/dev/null; " +
                "dumpsys window windows 2>/dev/null; echo __SCOUT_PS__; ps -A 2>/dev/null";
        String output = runRoot(command, 18);
        StringBuilder activity = new StringBuilder();
        StringBuilder processes = new StringBuilder();
        boolean active = false;

        for (String line : output.split("\\n")) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (!line.contains(PACKAGE_NAME)) continue;

            if (lower.contains("resumed") || lower.contains("topresumed") ||
                    lower.contains("mcurrentfocus") || lower.contains("activityrecord")) {
                if (activity.length() > 0) activity.append(" | ");
                activity.append(line.trim());
                if (MINI_RUNTIME.matcher(line).find()) active = true;
            }
            if (MINI_RUNTIME.matcher(line).find() &&
                    (lower.contains(":") || lower.contains("process"))) {
                if (processes.length() > 0) processes.append(" | ");
                processes.append(line.trim());
                active = true;
            }
        }
        return new Detection(active, activity.toString(), processes.toString());
    }

    private void exportCapture(Map<String, Stamp> files, String activity, String processes, String startedAt) {
        if (files == null || files.isEmpty()) {
            appendLog("没有发现可用的缓存变化。");
            return;
        }

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String baseName = "DouyinMiniGameScout_" + stamp;
        File stage = new File(getCacheDir(), baseName);
        if (!stage.mkdirs()) {
            appendLog("无法创建临时目录，导出失败。");
            return;
        }

        appendLog("开始导出候选文件：" + files.size() + " 项；单文件上限 " + readableBytes(MAX_FILE_BYTES) +
                "，总量上限 " + readableBytes(MAX_CAPTURE_BYTES) + "，最多 " + MAX_CAPTURE_FILES + " 项。");
        List<Map.Entry<String, Stamp>> sorted = new ArrayList<>(files.entrySet());
        Collections.sort(sorted, (a, b) -> {
            boolean ap = containsAny(a.getKey().toLowerCase(Locale.ROOT),
                    new String[]{"miniapp", "minigame", "game", "bundle", "package", "cache"});
            boolean bp = containsAny(b.getKey().toLowerCase(Locale.ROOT),
                    new String[]{"miniapp", "minigame", "game", "bundle", "package", "cache"});
            if (ap != bp) return ap ? -1 : 1;
            return Long.compare(b.getValue().size, a.getValue().size);
        });

        JSONArray manifest = new JSONArray();
        long total = 0L;
        int copied = 0;
        int attempted = 0;
        int failedCopy = 0;
        int skipped = 0;
        try {
            for (Map.Entry<String, Stamp> entry : sorted) {
                if (copied >= MAX_CAPTURE_FILES || total >= MAX_CAPTURE_BYTES) break;
                String source = entry.getKey();
                Stamp sig = entry.getValue();
                if (isBlocked(source) || sig.size > MAX_FILE_BYTES) { skipped++; continue; }
                String relative = relativePath(source);
                if (relative.isEmpty()) { skipped++; continue; }
                File target = new File(stage, relative);
                File parent = target.getParentFile();
                if (parent != null && !parent.mkdirs() && !parent.isDirectory()) { skipped++; continue; }
                attempted++;
                if (!copyRootFile(source, target)) {
                    failedCopy++;
                    target.delete();
                    continue;
                }
                long actual = target.length();
                if (actual <= 0 && sig.size > 0) {
                    failedCopy++;
                    target.delete();
                    continue;
                }
                total += actual;
                copied++;

                JSONObject item = new JSONObject();
                item.put("path", relative);
                item.put("size_bytes", actual);
                item.put("modified_epoch_seconds", sig.mtime);
                item.put("sha256", sha256(target));
                manifest.put(item);
            }

            if (copied == 0) {
                appendLog("复制统计：尝试读取=" + attempted + "，读取失败=" + failedCopy + "，跳过=" + skipped + "，成功=0。");
                appendLog("捕获到文件线索，但可读取文件为 0；可能是缓存权限、路径或文件格式限制。");
                deleteRecursively(stage);
                return;
            }

            JSONObject report = new JSONObject();
            report.put("tool", "DouyinMiniGameScout");
            report.put("version", "0.3.2-android-root");
            report.put("package", PACKAGE_NAME);
            report.put("started_local", startedAt);
            report.put("finished_local", nowIso());
            report.put("file_count", copied);
            report.put("total_bytes", total);
            report.put("activity_excerpt", activity == null ? "" : activity);
            report.put("process_excerpt", processes == null ? "" : processes);
            report.put("manifest", manifest);
            report.put("privacy", "Local-only capture. Sensitive paths and credential/session databases are excluded. No network upload or decryption.");
            File manifestFile = new File(stage, "capture_manifest.json");
            try (FileOutputStream out = new FileOutputStream(manifestFile)) {
                out.write((report.toString(2) + "\n").getBytes(StandardCharsets.UTF_8));
            }

            File zip = new File(getCacheDir(), baseName + ".zip");
            zipDirectory(stage, zip);
            Uri saved = publishToDownloads(zip, baseName + ".zip");
            if (saved != null) {
                appendLog("复制统计：尝试读取=" + attempted + "，读取失败=" + failedCopy + "，跳过=" + skipped + "，成功=" + copied + "。");
                appendLog("导出成功：" + baseName + ".zip");
                appendLog("保存位置：Download/DouyinMiniGameScout/");
                appendLog("本包文件数：" + copied + "，大小：" + readableBytes(zip.length()));
                appendLog("可从手机文件管理器的 Download/DouyinMiniGameScout 中发送 ZIP。");
                toast("捕获包已导出");
            } else {
                appendLog("无法写入公共 Download。临时 ZIP 位于：" + zip.getAbsolutePath());
            }
            zip.delete();
        } catch (Exception e) {
            appendLog("导出失败：" + safeMessage(e));
        } finally {
            deleteRecursively(stage);
        }
    }

    private String relativePath(String source) {
        if (source.startsWith(APP_ROOT + "/")) return "app/" + source.substring(APP_ROOT.length() + 1);
        if (source.startsWith(EXTERNAL_ROOT + "/")) return "external/" + source.substring(EXTERNAL_ROOT.length() + 1);
        return "";
    }

    private boolean copyRootFile(String source, File destination) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "cat " + quote(source)).start();
            try (InputStream in = process.getInputStream();
                 OutputStream out = new FileOutputStream(destination)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (Exception e) {
            if (process != null) process.destroyForcibly();
            return false;
        }
    }

    private void zipDirectory(File folder, File zipFile) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(zipFile))) {
            addToZip(folder, folder, zip);
        }
    }

    private void addToZip(File root, File file, ZipOutputStream zip) throws Exception {
        File[] children = file.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                addToZip(root, child, zip);
            } else if (child.isFile()) {
                String path = root.toURI().relativize(child.toURI()).getPath();
                zip.putNextEntry(new ZipEntry(path));
                try (InputStream in = new FileInputStream(child)) {
                    byte[] buffer = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buffer)) != -1) zip.write(buffer, 0, n);
                }
                zip.closeEntry();
            }
        }
    }

    private Uri publishToDownloads(File source, String displayName) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/DouyinMiniGameScout");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) return null;
        boolean success = false;
        try (InputStream in = new FileInputStream(source);
             OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new Exception("无法打开下载目录输出流");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            out.flush();
            success = true;
        } finally {
            if (success) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
            } else {
                getContentResolver().delete(uri, null, null);
            }
        }
        return uri;
    }

    private String sha256(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            StringBuilder result = new StringBuilder();
            for (byte b : digest.digest()) result.append(String.format(Locale.US, "%02x", b & 0xff));
            return result.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String runRoot(String command, int timeoutSeconds) throws Exception {
        Process process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) output.write(buffer, 0, n);
            } catch (Exception ignored) { }
        }, "root-command-reader");
        reader.start();
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new Exception("Root 命令超时：" + command.substring(0, Math.min(80, command.length())));
        }
        reader.join(3000L);
        String result = output.toString("UTF-8");
        if (process.exitValue() != 0 && result.trim().isEmpty()) {
            throw new Exception("Root 命令返回码 " + process.exitValue());
        }
        return result;
    }

    private static boolean isBlocked(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String block : BLOCKED_PARTS) if (lower.contains(block)) return true;
        String base = lower.substring(lower.lastIndexOf('/') + 1);
        String[] blockedFileNames = {
                "login data", "web data", "cookies", "history", "token", "password",
                "account", "session", "identity", "payment", "wallet"
        };
        for (String item : blockedFileNames) if (base.contains(item)) return true;
        return lower.endsWith(".db") || lower.endsWith(".sqlite") ||
                lower.endsWith(".sqlite3") || lower.endsWith(".wal") ||
                lower.endsWith(".shm") || lower.endsWith(".log");
    }

    private static boolean containsAny(String value, String[] values) {
        for (String item : values) if (value.contains(item)) return true;
        return false;
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String nowIso() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        return format.format(new Date());
    }

    private static String readableBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String safeMessage(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.trim().isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }

    private void appendLog(String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String line = "[" + time + "] " + message + "\n";
        synchronized (logBuffer) {
            logBuffer.append(line);
            if (logBuffer.length() > 180000) logBuffer.delete(0, logBuffer.length() - 140000);
        }
        mainHandler.post(() -> {
            if (logView == null) return;
            logView.append(line);
        });
    }

    private void setStatus(String status) {
        mainHandler.post(() -> {
            if (statusView != null) statusView.setText(status);
        });
    }

    private void toast(String message) {
        mainHandler.post(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        running = false;
        super.onDestroy();
    }

    private static final class Stamp {
        final long size;
        final long mtime;
        Stamp(long size, long mtime) { this.size = size; this.mtime = mtime; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Stamp)) return false;
            Stamp value = (Stamp) other;
            return size == value.size && mtime == value.mtime;
        }
        @Override public int hashCode() { return (int) (size * 31L + mtime); }
    }

    private static final class Detection {
        final boolean active;
        final String activity;
        final String processes;
        Detection(boolean active, String activity, String processes) {
            this.active = active;
            this.activity = activity;
            this.processes = processes;
        }
    }
}
