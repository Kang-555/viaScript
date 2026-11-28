你贴的是 **N_m3u8DL-RE（Beta 20251029）** 的命令行帮助文本，里面是用法、参数和选项说明。下面按功能分类做一个“中文注释版”梳理，方便你查参数。

---

## 一、基本用法

```bash
N_m3u8DL-RE <input> [options]
```

- `<input>`：输入 URL 或文件（m3u8、mpd 等）
- `[options]`：可选参数

---

## 二、目录与文件名

| 参数 | 说明 |
|---|---|
| `--tmp-dir <tmp-dir>` | 临时文件目录 |
| `--save-dir <save-dir>` | 输出目录 |
| `--save-name <save-name>` | 输出文件名 |
| `--save-pattern <save-pattern>` | 输出文件名模板，支持变量：`<SaveName>`、`<Id>`、`<Codecs>`、`<Language>`、`<Resolution>`、`<Bandwidth>`、`<MediaType>`、`<Channels>`、`<FrameRate>`、`<VideoRange>`、`<GroupId>`、`<Ext>` |
| `--log-file-path <log-file-path>` | 日志文件路径，例如 `C:\Logs\log.txt` |
| `--base-url <base-url>` | 设置 BaseURL |

示例：

```bash
--save-pattern "<SaveName>_<Resolution>_<Bandwidth>"
```

---

## 三、下载与网络

| 参数 | 说明 |
|---|---|
| `--thread-count <number>` | 下载线程数，默认 `6` |
| `--download-retry-count <number>` | 分片下载失败重试次数，默认 `3` |
| `--http-request-timeout <seconds>` | HTTP 请求超时秒数，默认 `100` |
| `--force-ansi-console` | 强制认为终端支持 ANSI 且可交互 |
| `--no-ansi-color` | 去除 ANSI 颜色 |
| `--use-system-proxy` | 使用系统默认代理，默认 `True` |
| `--custom-proxy <URL>` | 自定义 Web 请求代理，如 `http://127.0.0.1:8888` |
| `-R, --max-speed <SPEED>` | 限速，Mbps 或 Kbps，例如 `15M`、`100K` |
| `--append-url-params` | 把输入 URL 的参数追加到分片 URL，部分网站（如 kakao.com）需要，默认 `False` |
| `-H, --header <header>` | 自定义请求头，例如 `-H "Cookie: mycookie" -H "User-Agent: iOS"` |

---

## 四、自动选择与轨道选择

| 参数 | 说明 |
|---|---|
| `--auto-select` | 自动选择所有类型的最佳轨道，默认 `False` |
| `-sv, --select-video <OPTIONS>` | 用正则选择视频流，更多帮助：`--morehelp select-video` |
| `-sa, --select-audio <OPTIONS>` | 用正则选择音频流，更多帮助：`--morehelp select-audio` |
| `-ss, --select-subtitle <OPTIONS>` | 用正则选择字幕流，更多帮助：`--morehelp select-subtitle` |
| `-dv, --drop-video <OPTIONS>` | 用正则排除视频流 |
| `-da, --drop-audio <OPTIONS>` | 用正则排除音频流 |
| `-ds, --drop-subtitle <OPTIONS>` | 用正则排除字幕流 |
| `--sub-only` | 只选择字幕轨道，默认 `False` |

---

## 五、合并、跳过与校验

| 参数 | 说明 |
|---|---|
| `--skip-merge` | 跳过分片合并，默认 `False` |
| `--skip-download` | 跳过下载，默认 `False` |
| `--check-segments-count` | 检查实际下载分片数是否等于预期，默认 `True` |
| `--binary-merge` | 二进制合并，默认 `False` |
| `--use-ffmpeg-concat-demuxer` | 用 ffmpeg 合并时使用 concat demuxer 而不是 concat protocol，默认 `False` |
| `--del-after-done` | 完成后删除临时文件，默认 `True` |
| `--no-date-info` | 混流时不写入日期信息，默认 `False` |
| `--no-log` | 禁用日志文件输出，默认 `False` |
| `--write-meta-json` | 解析后写 meta json，默认 `True` |
| `-mt, --concurrent-download` | 同时下载选中的音视频和字幕，默认 `False` |
| `-M, --mux-after-done <OPTIONS>` | 全部完成后尝试混流，更多帮助：`--morehelp mux-after-done` |
| `--mux-import <OPTIONS>` | 启用 MuxAfterDone 时允许导入本地媒体文件，更多帮助：`--morehelp mux-import` |

---

## 六、字幕

| 参数 | 说明 |
|---|---|
| `--sub-format <SRT|VTT>` | 字幕输出格式，默认 `SRT` |
| `--auto-subtitle-fix` | 自动修复字幕，默认 `True` |
| `--live-fix-vtt-by-audio` | 通过读取音频文件开始时间修正 VTT 字幕，默认 `False` |

---

## 七、ffmpeg 与外部工具

| 参数 | 说明 |
|---|---|
| `--ffmpeg-binary-path <PATH>` | ffmpeg 可执行文件完整路径，如 `C:\Tools\ffmpeg.exe` |
| `--decryption-binary-path <PATH>` | MP4 解密工具完整路径，如 `C:\Tools\mp4decrypt.exe` |

---

## 八、解密

| 参数 | 说明 |
|---|---|
| `--key <key>` | 设置解密密钥，格式：`--key KID1:KEY1 --key KID2:KEY2`；若所有轨道同密钥可用 `--key KEY` |
| `--key-text-file <key-text-file>` | 设置 kid-key 文件，程序会按 KID 从文件中查找 KEY（不建议超大文件） |
| `--decryption-engine <FFMPEG|MP4DECRYPT|SHAKA_PACKAGER>` | 第三方解密程序，默认 `MP4DECRYPT` |
| `--mp4-real-time-decryption` | 实时解密 MP4 分片，默认 `False` |
| `--custom-hls-method <METHOD>` | 设置 HLS 加密方法：`AES_128`、`AES_128_ECB`、`CENC`、`CHACHA20`、`NONE`、`SAMPLE_AES`、`SAMPLE_AES_CTR`、`UNKNOWN` |
| `--custom-hls-key <FILE|HEX|BASE64>` | 设置 HLS 解密 key，可为文件、HEX 或 Base64 |
| `--custom-hls-iv <FILE|HEX|BASE64>` | 设置 HLS 解密 IV，可为文件、HEX 或 Base64 |

---

## 九、范围、任务与日志

| 参数 | 说明 |
|---|---|
| `--custom-range <RANGE>` | 只下载部分分片，更多帮助：`--morehelp custom-range` |
| `--task-start-at <yyyyMMddHHmmss>` | 任务在此时间之前不会开始 |
| `--log-level <DEBUG|ERROR|INFO|OFF|WARN>` | 日志级别，默认 `INFO` |
| `--ui-language <en-US|zh-CN|zh-TW>` | 界面语言 |
| `--urlprocessor-args <urlprocessor-args>` | 传给 URL Processor 的参数 |
| `--ad-keyword <REG>` | 设置广告分片 URL 关键词（正则） |
| `--disable-update-check` | 禁用版本更新检查，默认 `False` |
| `--allow-hls-multi-ext-map` | 允许 HLS 中多个 `#EXT-X-MAP`（实验性），默认 `False` |

---

## 十、直播相关

| 参数 | 说明 |
|---|---|
| `--live-perform-as-vod` | 把直播当点播下载，默认 `False` |
| `--live-real-time-merge` | 录制直播时实时合并为文件，默认 `False` |
| `--live-keep-segments` | 录制直播时保留分片（`liveRealTimeMerge` 启用时），默认 `True` |
| `--live-pipe-mux` | 通过管道 + ffmpeg 实时混流为 TS 文件（`liveRealTimeMerge` 启用时），默认 `False` |
| `--live-record-limit <HH:mm:ss>` | 直播录制时长限制 |
| `--live-wait-time <SEC>` | 手动设置直播播放列表刷新间隔 |
| `--live-take-count <NUM>` | 首次录制直播时下载的分片数，默认 `16` |

---

## 十一、帮助与版本

| 参数 | 说明 |
|---|---|
| `--morehelp <OPTION>` | 查看某个选项的更多帮助 |
| `-?, -h, --help` | 显示帮助和用法 |
| `--version` | 显示版本信息 |

---

## 十二、常用示例

**1. 自动选择最佳轨道并下载：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" --auto-select --save-dir ./downloads --save-name video
```

**2. 带 Cookie 和 UA 下载：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" -H "Cookie: mycookie" -H "User-Agent: iOS" --save-name video
```

**3. 指定视频/音频选择：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" -sv "res=1080" -sa "lang=zh" --save-name video
```

**4. 只下载字幕：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" --sub-only --sub-format SRT
```

**5. 解密：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" --key KID1:KEY1 --key KID2:KEY2
```

**6. 限速下载：**

```bash
N_m3u8DL-RE "https://example.com/video.m3u8" -R 10M
```

**7. 直播录制：**

```bash
N_m3u8DL-RE "https://example.com/live.m3u8" --live-real-time-merge --live-record-limit 01:00:00
```

---

如果你需要，我还可以继续帮你做其中一项：
1. 把这份帮助整理成**表格版 Markdown**；
2. 按“最常用参数”做一份**速查表**；
3. 针对某个具体场景（如下载加密 m3u8、直播录制、只下字幕）给出**完整命令模板**。