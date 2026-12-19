# DouyinMiniGameScout-Android

抖音小游戏通用资源巡检与线索检索工具（Android / Termux / Root 可选）

当前版本 0.1.0。此版本用于对设备上你明确指定、且有权访问的小游戏资源目录进行本地只读盘点，并从可读文本中寻找隐藏剧情、彩蛋和解锁线索。

## 功能
- 生成 manifest.csv：相对路径、文件大小、修改时间、扩展名、SHA-256。
- 生成 summary.json：文件数量、类型分布和大文件摘要。
- 使用 clue_finder.py 扫描 JS、JSON、HTML、XML、TXT 等可读文本，输出 clues.csv。
- 默认仅在本机生成结果，不复制整份游戏资源，不上传扫描结果。
- 默认跳过 Cookie、登录、账号、Token、支付、钱包和凭据等敏感目录。

## Android / Termux 安装
在 Termux 中执行：
    pkg update
    pkg install python git
    git clone https://github.com/jiwenhui0101-jwh/DouyinMiniGameScout-Android.git
    cd DouyinMiniGameScout-Android

## 第一步：确定资源目录
不要扫描整个 /data/data、/data/user 或整个手机存储。先确认某个明确的小游戏资源子目录。下面只是抖音目录候选，不保证不同设备/版本都存在：
- /data/user/0/com.ss.android.ugc.aweme/app_webview/
- /data/user/0/com.ss.android.ugc.aweme/cache/
- /data/user/0/com.ss.android.ugc.aweme/files/

Root 下可先只列目录来定位：
    su -c 'find /data/user/0/com.ss.android.ugc.aweme -maxdepth 3 -type d 2>/dev/null | head -n 80'

请进一步选中目标小游戏对应的具体子目录，不要把整个抖音应用数据目录作为扫描根目录。

## 第二步：建立清单
    python3 scout.py scan "/你确认过的/小游戏/资源目录" --out "$HOME/minigame-scout-output"

可选参数：--no-hash 跳过哈希；--max-file-mb 32 跳过超过 32 MB 的文件；--max-files 5000 最多记录 5000 个文件。

## 第三步：检索线索
    python3 clue_finder.py "/你确认过的/小游戏/文本资源目录" --out "$HOME/minigame-scout-output/clues.csv"

匹配结果只是人工复核线索，不代表一定存在隐藏关卡或彩蛋。

## 输出
    scout-output/
      manifest.csv
      summary.json
      clues.csv

## 边界与隐私
- 工具不会自动发现所有小游戏缓存；抖音不同版本和小游戏可能使用不同目录、格式和加载机制。
- 不解密受保护资源，不绕过登录/付费校验，不提取账号令牌，也无法还原服务端内容。
- 加密、压缩或编译文件不会被本工具解码。
- 不要把扫描结果或游戏资源上传到公开仓库；相对路径也可能暴露设备信息。
- GitHub Actions 只做源码语法检查和源码 ZIP 打包，不会访问手机或上传本地游戏数据。

## License
MIT，详见 LICENSE。