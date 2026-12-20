# AI 触控（AITouch）测试版更新仓库

**本仓库直接下载到的是完整 APK，不是安装器。** 安装器不放在这个仓库。

- 最新版本：**3.0.4**（versionCode 317）
- 完整 APK：[AITouch-3.0.4.apk](AITouch-3.0.4.apk)
- 版本/文件清单：[latest.json](latest.json)
- 支持文件：`support/chi_sim.traineddata.gz`
- 应用尚未上架，仍保留测试版提示与测试版风险说明。

## 安装器如何读取更新

安装器（单独分发）只缺 OCR 中文模型。它通过 GitHub 公共 API 的 raw 媒体类型读取本仓库的
`latest.json`，按其中地址和 SHA-256 下载支持文件或完整 APK（这样在 `raw.githubusercontent.com`
被网络拦截时也能取到同一份公开仓库文件）：

- `support`：`chi_sim.traineddata` 的 gzip 压缩包，安装器下载后解压到
  应用私有目录，再让 OCR 使用；压缩包和原始模型都校验长度与 SHA-256。
- `full`：完整 APK。安装器里的“直接下载完整包”会下载它，保存到手机的
  「下载/DSH-Go」，由你在文件管理器中打开安装。
- `versionCode` / `versionName`：给安装器/更新流程查看的当前版本号。

本仓库没有安装器 APK；GitHub 上的直接下载永远是完整 APK。

## 校验

| 文件 | 字节数 | SHA-256 |
|---|---:|---|
| AITouch-3.0.4.apk | 23386439 | `d0392846f3bed3665e76500ad8bfcb1cedb576e1f2dbf4a5992e01ef6b69594b` |
| support/chi_sim.traineddata.gz | 18453672 | `eb689d28f0379f226d007fcd34dd30e1c16544ae375184b7d2850734c6dccda4` |
| chi_sim.traineddata（解压后） | 42089623 | `323ae74d4a2ff49e932dbb4d6282fe0e67ddfafda075ec85803ecd077207454c` |

## 发布更新

更新版本时替换完整 APK，并同步更新 `latest.json` 里的版本号、文件大小与 SHA-256。
如果支持文件也变，更新 `support/` 并填写新的 `support.id` 和哈希。
