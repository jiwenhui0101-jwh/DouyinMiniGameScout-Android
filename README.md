# DouyinMiniGameScout

Android Root 本地抖音小游戏缓存监控与导出工具。

当前 Android APK：**0.5.0**。

## 0.5.0 改动

- 将代码拆分为 Config.kt、RootShell.kt、MonitorService.kt、Exporter.kt、MainActivity.kt 和 Logger.kt。
- Root 命令统一由 RootShell 执行：先尝试 PATH 中的 `su`，失败时探测 KernelSU / Magisk 常见绝对路径；stdout 与 stderr 由独立线程读取，支持 15 秒超时并终止进程。
- Root 诊断记录 `su -c 'id'`、`getenforce` 和 `ls -ld /data/data/com.ss.android.ugc.aweme/files/bdp/launchcache` 的 stdout、stderr、退出码与超时状态。
- 前台服务以 1.5 秒间隔扫描 `files/bdp/launchcache/appid_*`。第一次只建立基线，不导出；新的 AppID 或目录 mtime 增大后等待 2 秒稳定，再执行导出。
- AppID 必须符合 `^[A-Za-z0-9_]{1,64}$`，并通过 RootShell 的 stdin 脚本参数传递，不拼接为 shell 命令片段。
- 导出目录依次尝试 `/sdcard/Download`、`/storage/emulated/0/Download` 和 `/data/media/0/Download`。
- 导出 launchcache、Unity、sandbox 和匹配的 PlayerPrefs XML；额外 find 命中会排除 shared_prefs、数据库、Cookie、Token、账号和会话类路径。
- 生成 manifest.json，记录 AppID、mtime、输出目录、候选路径状态、find 命中和错误。
- 日志同时显示在界面并追加写入应用私有目录 `filesDir/monitor.log`。
- 前台通知显示监控状态和最近 AppID；提供通知权限请求、电池优化白名单入口和导出目录快捷打开。
- Manifest 不申请 INTERNET 权限；源抖音目录只读，不删除、不修改抖音数据，不自动关闭 SELinux，也不自动重启抖音。

## 使用

1. 安装 APK，打开后点击“请求 Root”，在 KernelSU 中允许本应用。
2. 等日志显示 `uid=0(root)`，再点击“开始监控”。
3. 切换到抖音打开小游戏。监控服务会先建立 launchcache 基线，再检测后续 AppID 新增或目录 mtime 变化。
4. 导出目录为 `Download/DouyinMiniGameCache/<appid>_<epoch秒>/`。
5. 点击“打开导出目录”查看文件。若没有导出，使用“复制运行日志”发送 `id`、SELinux、目录访问、扫描和复制错误信息。

建议将应用加入电池优化白名单，避免长时间后台时被系统限制。

## 重要限制

- 当前监控指标是 launchcache 下每个 `appid_*` 目录本身的 mtime。若小游戏只改写已有子目录内部文件，而没有引起该 AppID 根目录 mtime 变化，本轮轮询可能无法发现；这是目录 mtime 监控本身的限制。
- 某些抖音构建可能将应用数据放在不同的 mount namespace 中。若 Root 的 `id` 为 UID 0，但 `ls` 仍无法访问目标目录，日志会保留原始错误；本版本不会擅自执行 `setenforce 0` 或重启抖音。
- Android / KernelSU / Magisk 的 su 位置、授权交互和 SELinux 策略会因设备及版本不同而异。Root 可执行文件能启动不等于已经授权；以 `id` 返回 UID 0 为准。
- 15 秒是单次 Root 命令超时上限。大体积资源复制可能超时并只留下部分输出；manifest 会记录超时和错误。可在日志中查看具体失败内容。
- Unity PlayerPrefs XML 可能包含本地游戏进度或设置。导出包仅保存在本机 Download，不会自动上传；分享前请检查内容。

## 构建

GitHub Actions 工作流 `.github/workflows/build-debug-apk.yml` 在 main push 或手动触发时运行：

```bash
gradle assembleDebug --no-daemon
```

APK artifact 名称为 `app-debug`，同时发布 GitHub 预发布 Release。

## License

MIT，详见 LICENSE。
