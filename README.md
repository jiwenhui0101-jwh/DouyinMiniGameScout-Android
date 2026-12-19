# DouyinMiniGameScout

Android Root 本地抖音小游戏缓存监控与导出工具。

**当前版本：0.5.14（versionCode 22）**

## 主要能力

- 通过 KernelSU / KernelSU Next 的 su 授权执行只读目录探测。
- Root UID 0 验证与抖音 BDP mount namespace 访问验证分开进行。
- 监控 `files/bdp/launchcache/appid_*`，基线建立后检测新增 AppID 或缓存文件时间戳变化。
- AppID 变化后执行去抖，复制 launchcache、可选 Unity 与 sandbox 目录，以及 BDP / StarkContainer 范围内匹配的运行时文件。
- 导出脚本会在复制前后复核源 mtime；复制或 find 阶段有错误时返回非零状态。
- Kotlin 端应验证 OUTPUT、SOURCE_MTIME、DONE 协议记录与脚本退出码；仅当 manifest.json 写入并验证存在、导出协议完整且没有错误时，才报告成功。
- 输出目录位于 `Download/DouyinMiniGameCache`。
- 主界面提供“清空运行日志”，同步清空屏幕显示与内部 `monitor.log`，不删除导出缓存，也不停止监控。
- 不申请 INTERNET，不上传缓存，不修改或删除抖音源数据。

## 安装与使用

1. 使用 MT 管理器安装 GitHub Release 提供的 `app-debug.apk`。
2. 打开应用，点击“检查 Root 授权”。若 KernelSU 要求手动授权，在管理器超级用户列表中允许 `com.jiwenhui.minigamescout`。
3. 点击“开始监控”。服务会再次验证 UID 0 和 BDP 目录访问；未通过时会停止，不会继续扫描。
4. 打开抖音小游戏。程序先建立当前 AppID 基线，再监测后续变化。
5. 导出文件位于 `Download/DouyinMiniGameCache/<AppID>_<时间戳>/`。其中 `manifest.json` 记录源时间戳、候选目录、匹配项和错误。

## 版本识别与构建门禁

启动日志从 Android 已安装 APK 读取 versionName 和 versionCode，不使用硬编码版本文字。GitHub Actions 构建后使用 Android `aapt` 从 APK 本体提取版本信息，并与 `app/build.gradle` 对照；还会检查最终 APK 中不存在 INTERNET 权限并输出 SHA-256。任一校验失败，工作流不会上传 artifact 或创建 Release。

## 安全与限制

- 本工具只读取抖音小游戏缓存，并将副本写入 Download；不会删除或更改源缓存。
- 导出脚本会排除数据库、Cookie、Token、账号、会话、日志和 XML 等潜在隐私路径。分享导出文件前仍应自行检查内容。
- 如果小游戏持续写入缓存，导出会因为源 mtime 改变而失败，并交由监控服务重试，避免把混合状态的数据包标成成功。
- Android / KernelSU / Magisk 的授权与 mount namespace 行为受设备配置影响。UID 0 不等于能够访问 BDP；两个条件必须分别验证。
- 第一次扫描只建立基线，不导出已有目录。后续变化才触发自动导出。

## 构建

仓库的 `.github/workflows/build-debug-apk.yml` 会在 `main` 分支更新或手动触发时执行 `gradle assembleDebug --no-daemon`，验证 APK 元数据与权限后上传 artifact，并发布 GitHub 预发布 Release。

## License

MIT，详见 LICENSE。
