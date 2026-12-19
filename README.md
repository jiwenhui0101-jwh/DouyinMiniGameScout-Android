# DouyinMiniGameScout-Android

**抖音小游戏自动缓存采集与彩蛋线索分析工具（Android / Termux / Root）**

当前开发版：**0.2.0-auto-probe**。

## 目标使用流程

1. 在 Termux 启动自动采集器。
2. 正常打开抖音里的小游戏并游玩。
3. 采集器识别抖音小程序/小游戏运行状态，监控相关缓存目录中新建或更新的文件。
4. 小游戏退出后，采集器自动将本次捕获文件打成 ZIP。
5. 将 ZIP 发回 ChatGPT，继续分析脚本、文本、资源索引、图片及潜在线索。

## 手机端安装

在 Termux 中执行：
```sh
pkg update
pkg install python git
termux-setup-storage
git clone https://github.com/jiwenhui0101-jwh/DouyinMiniGameScout-Android.git
cd DouyinMiniGameScout-Android
```

第一次启动时，在 KernelSU 中允许 Termux 获取 Root 权限。

## 启动自动采集

```sh
python3 auto_capture.py
```

让 Termux 保持运行，再打开抖音小游戏。采集结束后 ZIP 默认保存在：

```text
~/storage/downloads/DouyinMiniGameScout/
```

若没有 Termux 共享存储授权，则保存在 `~/DouyinMiniGameScout/`。

## 工作方式与限制

- 自动识别结合抖音前台 Activity 名称，以及可能出现的 `:miniapp...` / `:minigame...` 子进程。
- 自动寻找目录名含 cache、miniapp、minigame、game、webview、download、bundle、package 等特征的候选缓存目录，并监控新建/更新文件。
- 对明确命名为 miniapp/game/bundle/package 的目录，也会尝试带上近期存在的缓存，以覆盖部分热启动场景。
- 这是基于运行状态和缓存变化的自动探测版，不保证适配抖音所有版本。热启动若完全复用旧缓存、缓存放在未识别目录或运行时 Activity 名称变化，可能漏采。
- 第一次测试建议完全退出抖音，启动采集器，再打开一个小游戏并玩一段时间，退出后等待 ZIP 生成。
- 如果没有检测到运行状态或 ZIP 缺少资源，把 Termux 输出内容和 ZIP 内的 `capture_manifest.json` 发回来，再按这台手机的实际进程名、Activity 和缓存位置适配。

## 采集范围与隐私

- 只从抖音候选缓存/资源目录复制文件，不会上传到 GitHub 或其他服务器。
- 跳过 Cookie、登录、账号、认证、Token、支付、凭据、会话及常见数据库/日志文件。
- 不解密受保护资源、不绕过登录或付费校验、不提取账号令牌。
- 默认限制单文件 80 MB、单次总量 250 MB、最多 3000 个文件，可通过参数调整。
- 缓存可能含有应用私有信息；分享 ZIP 前请先检查，不要上传到公开仓库。

## 手动分析工具

仍保留已知目录扫描及文本关键词检索：
```sh
python3 scout.py scan "/已确认的资源目录" --out "$HOME/minigame-scout-output"
python3 clue_finder.py "/已确认的文本资源目录" --out "$HOME/minigame-scout-output/clues.csv"
```

## 云端构建

GitHub Actions 会检查 Python 语法、运行 CLI 帮助测试并生成源码 ZIP；它不会连接手机或访问本地缓存。

## License

MIT，详见 `LICENSE`。