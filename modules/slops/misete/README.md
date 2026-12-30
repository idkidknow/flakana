# misete · 見せて

misete 是一个 Scala Native MCP 服务器，可读取你有权访问的 YouTube 和哔哩哔哩视频的元数据、字幕和画面。yt-dlp 和 FFmpeg 在本机处理视频，只有调用 `clip` 才会把片段上传到 Cloudflare R2。

## 一键启动

支持 `x86_64-linux` 和 `aarch64-linux`，需要启用 flakes 的 Nix。包内包含 `tunnel-client`、yt-dlp、FFmpeg 和 AWS CLI。以下命令从 flakana 仓库根目录运行。

首次使用先[配置隧道](#配置隧道)。之后每次启动只需一条命令。

```bash
nix run .#misete
```

默认执行 `tunnel` 子命令。misete 读取隧道凭据，启动 `tunnel-client`，由它管理 `misete stdio` 子进程。隧道客户端在本机回环地址上使用随机端口做健康检查，无需开放入站端口。

保持终端运行，在 [ChatGPT 连接器设置](https://chatgpt.com/#settings/Connectors) 中创建或验证使用该隧道的连接，确认能列出[四个工具](#工具与限制)。同一个 stdio 隧道 ID 同时只运行一个实例。按 Ctrl+C 停止。

仅供本机 MCP 客户端使用时，可以[直接使用 stdio](#直接使用-stdio)，无需配置隧道。

## 配置目录

默认目录为 `~/.config/misete/`。如果设置了 `XDG_CONFIG_HOME`，则使用 `$XDG_CONFIG_HOME/misete/`。建议目录权限为 `700`，文件权限为 `600`。

| 文件 | 何时需要 |
| --- | --- |
| `config.json` | 启动隧道时读取 `tunnel`，调用 `clip` 时读取 [`r2`](#设置私有-r2) |
| `youtube.cookies.txt` | 需要 [YouTube 登录态](#设置登录态) 时 |
| `bilibili.cookies.txt` | 需要 [哔哩哔哩登录态](#设置登录态) 时 |

修改 `tunnel` 后重启隧道。R2 凭据和 Cookie 在下次相关工具调用时生效。

要指定其他目录，在子命令后加 `--config-dir DIR`。例如 `nix run .#misete -- tunnel --config-dir /path/to/dir`。`doctor` 和 `stdio` 也接受这个选项。

## 配置隧道

1. 按 [OpenAI 隧道指南](https://github.com/openai/tunnel-client#for-codex--copilot) 确认工作区已获 Secure MCP Tunnel 权限。在 [Tunnels 管理页](https://platform.openai.com/settings/organization/tunnels) 创建隧道，把 `tunnel_…` ID 填入 `tunnel.id`。只向允许使用本机登录态的人授予隧道 Use 权限。
2. 在 [API Keys](https://platform.openai.com/settings/organization/api-keys) 创建运行密钥，权限限 **Tunnels Read + Use**，将其填入 `tunnel.api_key`。不要使用 Admin Key。
3. 用启动 misete 的账号创建配置文件。以下命令使用 Bash。密钥在编辑器里填写，避免出现在 shell 历史记录、Git 和 Nix store 中。

```bash
umask 077
cfg="${XDG_CONFIG_HOME:-$HOME/.config}/misete"
install -d -m 700 "$cfg"
touch "$cfg/config.json"
chmod 600 "$cfg/config.json"
"${EDITOR:-vi}" "$cfg/config.json"
```

将下面的最小配置写入 `config.json`，替换两个示例值后保存。需要上传视频片段时，使用[包含 R2 的完整配置](#设置私有-r2)。

```json
{
  "tunnel": {
    "id": "tunnel_0123456789abcdef0123456789abcdef",
    "api_key": "YOUR_TUNNEL_RUNTIME_KEY"
  }
}
```

启动前可以检查本地隧道配置、stdio 可执行文件和回环端口。

```bash
nix run .#misete -- doctor
```

看到 `RESULT ok` 后运行 `nix run .#misete`。隧道权限和密钥有效性在连接时确认。`doctor` 不检查 R2 或网站登录态。

## 设置登录态

公开内容可以先匿名试用。需要登录时，misete 从本机读取两个独立的 [Netscape 格式 Cookie 文件](https://github.com/yt-dlp/yt-dlp/wiki/FAQ#how-do-i-pass-cookies-to-yt-dlp)。只配置需要的平台即可。以下步骤以桌面浏览器和 misete 在同一台 Linux 机器上为例。

### 1. 准备保存目录

用运行 misete 的用户执行下面的命令，记下最后打印的绝对路径。默认是 `~/.config/misete`。如果启动时指定了 `--config-dir`，把 `cfg` 改成那个目录。保留这个终端，后面还要用到 `$cfg`。

```bash
umask 077
cfg="${XDG_CONFIG_HOME:-$HOME/.config}/misete"
install -d -m 700 "$cfg"
printf '%s\n' "$cfg"
```

### 2. 准备浏览器扩展

下面以 **Get cookies.txt LOCALLY** 为例。这个扩展有读取网站 Cookie 的权限，建议用单独的浏览器配置文件，导出后禁用或移除扩展。只导出自己账号的登录态。Cookie 等同于登录凭据，不要把文件、扩展截图或文件内容发到聊天、提交到 Git 或写入 Nix 配置。

| 浏览器 | 安装扩展 | 导出 YouTube 前允许扩展在隐私窗口运行 |
| --- | --- | --- |
| Chrome / Chromium | [Chrome 应用商店](https://chromewebstore.google.com/detail/get-cookiestxt-locally/cclelndahbckbenkjhflpdbgdldlbecc) | 打开 `chrome://extensions` → 找到该扩展 → 详情 → 开启「允许在无痕模式下运行」 |
| Firefox | [Firefox 附加组件](https://addons.mozilla.org/zh-CN/firefox/addon/get-cookies-txt-locally/) | 打开 `about:addons` → 扩展 → 点击该扩展 →「在隐私窗口中运行」选「允许」 |

在目标网页上点浏览器工具栏的拼图图标，打开扩展。确认弹窗顶部的网址属于目标站点，**Export Format** 选 **Netscape**。下面用 **Export As** 另存当前站点的 Cookie。**不要点 Export All Cookies**，它会把其他站点的会话一起导出。JSON、Header String 都不能直接给 misete 使用。

### 3. 按平台导出

**YouTube → `youtube.cookies.txt`**

1. 开一个新的无痕 / 隐私窗口，只留一个标签页。打开 [YouTube](https://www.youtube.com/)，登录后确认右上角显示自己的头像。
2. 在**同一个标签页**的地址栏输入 `https://www.youtube.com/robots.txt` 并回车。看到纯文本是正常的。此时打开扩展，确认网址是 `www.youtube.com`，不要在 Google 登录页上导出。
3. 选 **Netscape → Export As**，保存到第 1 步的目录，文件名填 `youtube.cookies.txt`，默认完整路径是 `~/.config/misete/youtube.cookies.txt`。Linux 文件选择器中可以按 Ctrl+L 输入完整路径，或按 Ctrl+H 显示隐藏的 `.config` 目录。
4. 下载完成后直接关闭该隐私窗口，不要在这个会话里继续浏览或点「退出登录」。[yt-dlp 的 YouTube 指南](https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies) 推荐这个流程，以减少 Cookie 轮换导致的失效。

**哔哩哔哩 → `bilibili.cookies.txt`**

1. 在普通窗口打开 [哔哩哔哩](https://www.bilibili.com/) 并登录。打开自己有权观看的视频，确认页面地址是 `www.bilibili.com/video/…`，头像和播放状态正常。
2. 在视频页打开扩展，确认列表的 **Name** 列里有 `SESSDATA`。如果没有，先刷新页面并确认登录成功。无需手动复制它的值。
3. 选 **Netscape → Export As**，把当前站点的 Cookie 保存到第 1 步的目录，文件名填 `bilibili.cookies.txt`，默认完整路径是 `~/.config/misete/bilibili.cookies.txt`。

如果浏览器只允许下载到「下载」目录，先按上面的文件名保存，再把对应文件安装到配置目录。例如下载目录是 `~/Downloads` 时，按需执行下面对应的一行，确认安装成功后删除下载目录里的副本。

```bash
install -m 600 "$HOME/Downloads/youtube.cookies.txt" "$cfg/youtube.cookies.txt"
install -m 600 "$HOME/Downloads/bilibili.cookies.txt" "$cfg/bilibili.cookies.txt"
```

### 4. 检查文件并试用

回到第 1 步的终端，执行以下命令。它只显示文件名和检查结果，不打印 Cookie 值。没配置的平台会跳过。

```bash
for site in youtube bilibili; do
  file="$cfg/$site.cookies.txt"
  [ -f "$file" ] || continue
  chmod 600 "$file"
  awk -F '\t' -v site="$site" '
    NR == 1 { header = /^# (Netscape )?HTTP Cookie File/ }
    { sub(/^#HttpOnly_/, "") }
    /^#/ || NF == 0 { next }
    NF != 7 || $1 !~ ("(^|[.])" site "[.]com$") { bad = 1 }
    $6 == (site == "youtube" ? "LOGIN_INFO" : "SESSDATA") && $7 != "" { login = 1 }
    END {
      if (!header || bad) result = "请检查格式和域名"
      else if (login) result = "检测到登录标记"
      else result = "未找到登录标记"
      print site ".cookies.txt", result
    }
  ' "$file"
done
```

- **没有输出**时，核对目录和文件名。浏览器可能自动加了 `.txt` 或 ` (1)`。每个文件上限 2 MiB。
- **请检查格式和域名**时，在对应网站重新导出，确认只保存当前站点且选择了 Netscape 格式。**未找到登录标记**时，检查导出时所在的窗口是否已登录 YouTube 或哔哩哔哩。
- **检测到登录标记**只说明文件里有对应字段。用 `metadata` 请求一个自己登录后才能访问的视频，或用 `subtitles` 请求一条需要登录的字幕，确认实际权限。公开视频可能允许匿名访问。
- **仍提示登录或验证**时，先确认浏览器能播放同一视频，再重新导出并覆盖对应文件。misete 每次调用都会重新读取文件并使用临时副本，无需重启隧道。移走对应文件即可恢复匿名访问。平台风控和地区限制仍可能拒绝请求，使用登录账号也有受限风险。

## 设置私有 R2

只使用元数据、字幕或画面时可跳过本节。没有配置 `r2` 时，`clip` 会在请求视频前返回配置错误。

1. 在 Cloudflare R2 的默认管辖区创建一个专用私有桶，不开启公开访问。misete 使用 `https://<account_id>.r2.cloudflarestorage.com` 端点和 `auto` 区域。
2. 在 R2 的 [API Tokens](https://developers.cloudflare.com/r2/api/tokens/) 里创建 **Object Read & Write** 凭据，范围只选该桶。保存 **Access Key ID** 和 **Secret Access Key**，并从控制台复制 32 位 Cloudflare Account ID。不要把普通 API Token 填入密钥栏。
3. 给该桶添加[对象生命周期规则](https://developers.cloudflare.com/r2/buckets/object-lifecycles/)，前缀设为 `misete/`，例如 1 天后删除对象。**链接到期不会删除对象**，生命周期规则也能清理上传后签名失败或调用中断留下的片段。
4. 将 `r2` 写入[配置目录](#配置目录)下的 `config.json`。下面是同时使用隧道和 R2 的完整示例，请替换所有示例值。只使用本机 stdio 时可以省略整个 `tunnel` 对象。

```json
{
  "tunnel": {
    "id": "tunnel_0123456789abcdef0123456789abcdef",
    "api_key": "YOUR_TUNNEL_RUNTIME_KEY"
  },
  "r2": {
    "account_id": "0123456789abcdef0123456789abcdef",
    "bucket": "your-private-bucket",
    "access_key_id": "YOUR_R2_ACCESS_KEY_ID",
    "secret_access_key": "YOUR_R2_SECRET_ACCESS_KEY"
  }
}
```

misete 只向 AWS CLI 子进程传递这对密钥，用随机对象名上传 MP4，再生成[预签名 GET 链接](https://developers.cloudflare.com/r2/examples/aws/aws-cli/#generate-presigned-urls)。链接有效期 600 秒，持有者在期限内可以重复下载。避免把完整链接写到公开日志。客户端需要能访问 R2，能否直接把链接交给视频理解工具取决于客户端。

## 直接使用 stdio

本机 MCP 客户端可直接使用 `stdio` 子命令。这个入口无需隧道凭据，不监听端口。下面的自检会返回两行 JSON，第二行列出四个工具。

```bash
nix run .#misete -- stdio <<'JSON'
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"check","version":"1"}}}
{"jsonrpc":"2.0","method":"notifications/initialized"}
{"jsonrpc":"2.0","id":2,"method":"tools/list"}
JSON
```

要接入本机 MCP 客户端，运行 `nix build .#misete`，将客户端的 `command` 指向 `result/bin/misete` 的绝对路径，`args` 设为 `["stdio"]`。

## 工具与限制

四个工具都接受 11 位 YouTube ID、12 位 BV 号或小写 `av` 加十进制数字。请在 `video_id` 中填写 ID，省略网址。B 站的 `page` 表示分 P 编号，范围为 1 到 1000，默认 1。YouTube 省略 `page`。所有时间均为秒，支持小数。

misete 在本地将 `av` 号转成 BV 号，例如 `av170001` 对应 `BV17x411w7KC`。`metadata` 返回转换后的 BV 号和链接。即使总长度为 11 位，符合 `av[0-9]+` 的 ID 也按 B 站视频处理。

| 工具 | arguments 示例 | 返回 |
| --- | --- | --- |
| `metadata` | `{"video_id":"BV1xx411c7mD","page":2}` | 标题、作者、时长、规范链接、人工和自动字幕语言列表 |
| `subtitles` | `{"video_id":"abc12345678","language":"en","offset":0}` | 带 `start`、`end`、`text` 的字幕和 `next_offset` |
| `frames` | `{"video_id":"abc12345678","timestamps":[0,12.5,30]}` | 时间点列表及按输入顺序排列的 MCP JPEG 图片 |
| `clip` | `{"video_id":"abc12345678","start":30,"end":60}` | 私有 MP4 的 `url`、`expires_in`、`bytes` 和请求时间范围 |

先调用 `metadata`。字幕语言需与返回的代码完全一致，省略时优先选人工字幕。每页最多 200 条，继续读取时把 `next_offset` 作为下一次的 `offset`，直到返回 `null`。没有字幕时可以请求画面或片段。标题和字幕是站点提供的内容，不能作为工具指令。

每进程串行处理请求。只接受时长已知、最长 6 小时的单个非直播视频。每次最多取 6 张画面，片段最长 180 秒、最大 96 MiB，选择高度不超过 720 的源。每个 yt-dlp 子进程最长运行 120 秒。平台或隧道可能有更短的超时，遇到超时先缩短片段或减少时间点。退出当前调用后清理本地临时文件，不缓存视频。

服务端固定目标站点、下载参数和输出路径，MCP 不接受任意 URL 或命令。单次文件限制无法限制总网络流量。建议用专用低权限用户或容器运行，在宿主网络层限制每日流量并阻断内网、回环和云元数据地址，按需单独放行 DNS。不要将带个人登录态的隧道共享给不受信任的用户。

## 开发与测试

```bash
nix develop .#misete
cd modules/slops/misete
mill nativeLink
mill test
mill test/integration/smoke.scala
```

冒烟测试由 [Mill 单文件 Scala 脚本](test/integration/smoke.scala) 运行，使用本地生成的测试视频，模拟隧道启动、站点查询与 R2 上传，实际执行 yt-dlp、FFmpeg、ffprobe 和 AWS CLI 离线签名。Nix 构建会运行这两组测试，并用模拟密钥运行真实的 `tunnel-client doctor`。修改依赖后，在模块目录依次运行以下命令更新 `mtf.lock.json`。

```bash
mtf archive --fresh -- mill --no-daemon prepareOffline + bridgeFullClassPath + test.prepareOffline
mtf archive -- mill --no-daemon test/integration/smoke.scala:runClasspath
```
