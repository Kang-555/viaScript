# TS 转 MP4

一个完全免费、开源、无需网络的 Android TS 合并与 MP4 封装工具。默认处理模式只复制音视频码流，不重新编码、不压缩；实际速度取决于文件总量与设备存储性能。

## 功能

- 批量导入 `.ts` / `.tsv`，或选择包含本地媒体播放列表的文件夹
- 文件名自然排序、反序、拖动与上下微调
- HLS AES-128 和手动 16 字节密钥/IV
- FFmpeg 原生流复制，必要时由用户主动选择 H.264/AAC 兼容转码
- 后台处理、通知进度、取消、双语界面和详细脱敏日志
- 运行时无网络权限、无广告、无统计、无账户

## 构建

要求 Android SDK 36、JDK 17+、NDK r28c。构建前先运行 FFmpeg 脚本，它会下载并校验 FFmpeg 9.0.1，为 `arm64-v8a` 生成精简的静态库。Debug 与 Release 都会在缺少原生 FFmpeg 时直接停止构建，避免误发占位版本。

```bash
./scripts/build-ffmpeg.sh
./gradlew test lint assembleDebug
```

Windows 可直接运行：

```powershell
.\scripts\build-ffmpeg-windows.ps1 -Abi arm64-v8a
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug --offline
```

Windows 脚本会在项目内准备隔离的 Cygwin 构建工具，不修改系统环境变量。应用源代码采用 GPL-3.0-or-later；FFmpeg 保持其 LGPL-2.1-or-later 许可，详见 `NOTICE.md`。

## Release 签名

Release 构建从用户目录下的 `.android/ts2mp4-release.properties` 读取签名：

```properties
storeFile=C:\\path\\outside-repository\\ts2mp4-release.keystore
storePassword=<private>
keyAlias=ts2mp4-release
keyPassword=<private>
```

密钥库和密码文件不应放入仓库或发布包。缺少该配置时 Release 任务会立即失败，不会回退使用 Debug 签名。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease --offline
```

GitHub Actions 的普通 push/PR 会从锁定源码构建 FFmpeg，并运行 Debug JVM 测试和 Lint。手动触发 Release 工作流前，需要在仓库 Actions secrets 中配置：

- `TS2MP4_RELEASE_KEYSTORE_BASE64`
- `TS2MP4_RELEASE_STORE_PASSWORD`
- `TS2MP4_RELEASE_KEY_ALIAS`
- `TS2MP4_RELEASE_KEY_PASSWORD`

密钥库内容应以单行 Base64 保存。工作流只在临时 Runner 中还原签名材料，并在构建结束后删除；正式密钥仍应离线长期备份。

## 支持边界

首版仅解析本地 TS 媒体播放列表，支持 `METHOD=NONE` 和 `METHOD=AES-128`。不支持联网 M3U8、主播放列表、SAMPLE-AES、fMP4、字幕输出、任务队列或断点续传。

原生流复制路径保留全部可封装音轨。兼容转码由 MediaCodec 仅生成 H.264 视频，再由原生 FFmpeg 复制所有 AAC 音轨、将其他受支持音轨转为 AAC 并完成最终 MP4 封装；硬件编码器若改变分辨率超过允许的对齐范围或长时间无输出，任务会明确中止，不会静默降级。
