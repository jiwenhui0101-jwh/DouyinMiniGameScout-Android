# DouyinMiniGameScout-Android

抖音小游戏运行识别与缓存变化捕获工具（Android / Root）。

当前 Android APK 版本：**0.4.0**。同时保留 Termux/Python 命令行工具作为备用方案。

## Android APK 功能

- Root 授权检查（KernelSU / Magisk）。
- 识别抖音小游戏相关 Activity / 进程特征。
- 使用 inotify 监视 `files/bdp/launchcache`、`files/StarkContainer/Unity`、`files/bdp/sandbox/user` 和 `files/StarkContainer/feedbacklog`，同时保留候选目录轮询扫描。
- 内置 ARM64/ARMv7 原生 inotify 监控器，定向监控抖音小游戏 launchcache、Unity、H5 sandbox 和 feedbacklog 路径，捕获目录创建、移动、修改和写入完成事件；新子目录会动态添加监控。
- 检测到 AppID 后定向扫描对应 launchcache、Unity、sandbox、feedbacklog 目录，并只额外读取该 AppID 对应的 PlayerPrefs XML，不扫描整个 shared_prefs 目录。
- 保留 3 秒轮询快照作为事件补偿，避免单纯依赖文件事件造成漏项。
- 提供一键环境诊断（候选目录、文件数量、修改时间、扩展名、运行识别状态）和一键复制运行日志。
- 导出时记录尝试读取、失败、跳过、成功的文件数量，并提高单文件及总捕获容量。
- 导出 ZIP，包含捕获文件和 `capture_manifest.json`（大小、修改时间、SHA-256）。
- 自动识别不成功时，可启用手动模式；手动模式会监视候选缓存变化，并在停止时导出。

## 安装和使用

1. 从 GitHub Releases 下载 `DouyinMiniGameScout-0.4.0-debug.apk` 并安装。
2. 打开应用，在 KernelSU / Magisk 授权弹窗中允许 Root。
3. 推荐先点“检查 Root 授权”，确认 UID 0。
4. 点“开始自动捕获”，再切换到抖音并打开要检查的小游戏。
5. 退出小游戏后，工具会在检测到运行特征消失一段时间后自动打包；也可以回到工具点“结束并导出当前捕获”。
6. 若该抖音版本的 Activity / 进程名称没有被自动识别，点“手动模式”，再打开小游戏；结束后点“结束并导出当前捕获”。
7. ZIP 保存在手机的 `Download/DouyinMiniGameScout/` 目录。
8. 若没有导出 ZIP，先点“一键诊断环境”，再点“一键复制运行日志”，把完整日志发回以定位具体目录和读取环节。

建议在打开小游戏之前启动监测。切换到抖音时不要从最近任务中清理本工具。

## 自动识别的限制

抖音不同版本、不同小游戏引擎和不同设备的缓存目录及进程命名可能不同。自动识别依赖可观察到的 Activity / 进程名称特征；某些版本可能识别不到，需使用手动模式。候选缓存目录也不是小游戏专属目录，因此请尽量在监测期间只打开目标小游戏，以减少无关缓存。

本工具只能捕获本机 Root 可访问、且位于筛选目录中的文件变化。它不能保证捕获所有小游戏资源，也不能读取服务端内容、解密受保护文件或还原编译内容。

## 隐私与安全边界

- 只在本机处理，APK 不包含网络上传逻辑。
- 排除 Cookie、登录、账号、Token、凭据、支付、会话、浏览历史等敏感路径及数据库/日志类文件；仅对检测到的 AppID 读取对应的一个 Unity PlayerPrefs XML（可能包含本地游戏进度和设置），不会复制整个 shared_prefs 目录。
- 仅对候选缓存目录做文件清单和变化监测，不扫描整个手机存储或整个系统目录。
- 不绕过游戏登录、付费、服务端授权或反作弊机制。
- 不要将包含私人信息的捕获包上传到公开仓库；分享之前先检查 ZIP 内容。

## 云编译

每次向 main 分支推送 Android 工程或构建配置变更，GitHub Actions 会执行：

```bash
gradle :app:assembleDebug
```

成功后会同时上传 Actions Artifact，并创建一个带 APK 的预发布 Release。

## Termux / Python 备用工具

现有 `scout.py`、`clue_finder.py` 和 `auto_capture.py` 可在已安装 Python 的 Termux 环境使用。Termux 方式详见各脚本的 `--help` 和历史说明。

## License

MIT，详见 LICENSE。
