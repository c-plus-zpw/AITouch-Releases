# AI 触控（AITouch）测试版更新仓库

**本仓库直接下载到的是完整 APK，不是安装器。** 安装器不放在这个仓库。

- 最新版本：**3.0.6**（versionCode 319）
- 完整 APK：[AITouch-3.0.6.apk](AITouch-3.0.6.apk)
- 版本/文件清单：[latest.json](latest.json)
- 支持文件：`support/chi_sim.traineddata.gz`
- 应用尚未上架，仍保留测试版提示与测试版风险说明。

## 3.0.6 修复

- 修复安装器 OCR 模型状态：模型代次/哈希强制校验，旧安装器升级后会重新下载并安装模型；避免旧模型残留。
- 修复深色界面 OCR：首次识别 0 行且画面偏暗时自动反色复测。
- 3.0.5 的 8 线程下载、夜间提示、10:00 系统闹钟、锁屏前台服务保持不变。

## 3.0.5 更新

- 支持文件与完整包在服务端支持时使用 **8 线程分块下载**，末了仍校验长度和 SHA-256。
- 安装器在夜间（23:00–07:00）会提示是否自动推迟到下一个 10:00。
- 选择推迟后，由系统 AlarmClock 精确闹钟唤醒，前台下载服务在锁屏下继续，并显示进度通知。
- 会引导用户允许“闹钟和提醒（精确闹钟）”、忽略电池优化；Android 13+ 会请求通知权限。
- 隐私政策升级到 v1.2（测试版）。完整包与安装器同包名、同签名。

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
| AITouch-3.0.6.apk | 23402901 | `2de4181366086e27d36b9d14607fceb16e67c19cad308e44866e12544458f503` |
| AITouch-3.0.5.apk（旧版） | 23398805 | `82ee23c7deb27c61ddd0aec848e3729adcc0f2402a942705ccc09d3d79cc0476` |
| AITouch-3.0.4.apk（旧版） | 23386439 | `d0392846f3bed3665e76500ad8bfcb1cedb576e1f2dbf4a5992e01ef6b69594b` |
| support/chi_sim.traineddata.gz | 18453672 | `eb689d28f0379f226d007fcd34dd30e1c16544ae375184b7d2850734c6dccda4` |
| chi_sim.traineddata（解压后） | 42089623 | `323ae74d4a2ff49e932dbb4d6282fe0e67ddfafda075ec85803ecd077207454c` |

## 发布更新

更新版本时替换完整 APK，并同步更新 `latest.json` 里的版本号、文件大小与 SHA-256。
如果支持文件也变，更新 `support/` 并填写新的 `support.id` 和哈希。
