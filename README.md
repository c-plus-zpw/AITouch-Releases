# AI 触控（AITouch）测试版更新仓库

**本仓库直接下载到的是完整 APK，不是安装器。** 安装器不放在这个仓库。
本仓库另提供更新清单、本地模型、技能包、修复说明和隐私政策。

- 最新版本：**3.2.0**（versionCode 325）
- 完整 APK：[AITouch-3.2.0（用户包）.apk](AITouch-3.2.0（用户包）.apk)
- 版本/文件清单：[latest.json](latest.json)
- 修复说明：[AITouch-3.2.0-修复说明.txt](AITouch-3.2.0-修复说明.txt)
- 配套技能：[aitouch-skill-v46.zip](aitouch-skill-v46.zip)
- 隐私政策：[privacy-policy.html](privacy-policy.html)（v1.4）
- 第三方开源许可：[THIRD_PARTY_LICENSES.txt](THIRD_PARTY_LICENSES.txt)
- 标准中文模型：`support/chi_sim.traineddata.gz`
- 中文高精度模型：`support/chi_sim_best.traineddata.gz`
- 英文高精度模型：`support/eng_best.traineddata.gz`
- 应用尚未上架，仍保留测试版提示与测试版风险说明。

## 3.2.0 更新

- 安全开关集中到「自检&设置 → 安全」；全部改为整行长按 3 秒切换，显示行内进度，
  不再使用右侧开关，也不再点阵二次确认。提示条与音量键急停继续互相兜底。
- 新增「免确认与无限授权」多选（默认关闭）：可关闭调用方确认、取消 15 分钟授权并显示 ∞、
  关闭配对卡 8 位验证码。勾选项会记住；生效状态仅当前进程，重启 App/手机后需重新长按开启。
- 开启满 1 小时弹安全确认；5 分钟不选、锁屏/息屏、系统免打扰、视频或媒体播放中不弹并
  自动关闭，下次打开 App 说明原因。
- 「增加验证难度」可关闭首次 8 位验证码（对后续配对持续生效），或开启点阵乱序；
  宽松模式里的关闭 8 位验证码只在该模式生效期间有效。
- 点阵数字默认随机旋转；开启「高强度混淆」后混入罗马数字 Ⅰ–Ⅵ，数字仍保留；
  8 位验证码不变。
- 隐私政策升到 v1.4（PRIVACY_VERSION=5），升级后需重新同意；用户包未新增系统权限。
- 配套技能 v46：适配 autoPaired / codeRequired / consentInfinite。

## 3.1.0 更新

- 配对验证卡和点阵授权卡可上下左右拖动；松手 X 自动回中，Y 保留。
- 新增应用访问名单：默认白名单，可切黑名单；黑名单默认加入微信、银行、证券/股票、彩票类应用，
  并默认拦截无桌面入口应用，可在完整应用目录中逐个取消。列表显示应用名和包名。
- 新增本机访问与操作审计：记录 AI 自称（序号+名称）、调用程序、接口、动作、目标、结果和会话事件；
  输入文本不记原文、密钥/验证码/令牌不写入；设置页可看/保存，`GET /audit` 需会话。
- AI 每次调用必须带 `X-AI-Id` 自报序号；每次 `/use` 前，同一调用程序+同一 AI 5 分钟内只弹一次
  调用方确认卡（左“继续操控”不加高亮、右“取消操控”高亮），对不上号时显示
  “调用方有可能不是 xxx，请谨慎使用”。
- 配对成功后不再自动开会话；必须 `/use` 并通过调用方确认。旧客户端会被 428 `ai_identity_required` 拒绝。
- 隐私政策升到 v1.3（PRIVACY_VERSION=4），首次打开需重新同意。仍不提供 API key。
- 配套技能 v45：`aitouch.py` 每条操作命令必须带 `--ai N`；云端 `/tmp/at.py` 支持
  `--ai N` 或 `AITOUCH_AI=N`。序号表见修复说明和技能文档。

## 3.0.10 修复

- 修复 Tesseract 5 下 OCR 始终返回 0 行的问题：`Ocr.readLines()` 在 `setImage()` 后先调用
  `getUTF8Text()` 触发识别，再调用 `getResultIterator()` 读取文字框。
- 受影响的是整个 OCR 识别与 `/ocr` 的敏感页兜底；RT Lab Case D 等 Canvas / 图片页面
  需要重新在真机上复测。
- 3.0.9 的第三方许可页、3.0.8 的模型组合与保存路径、本地模型文件均不变。

## 3.0.9 更新

- 应用内新增“第三方开源许可”页：设置 → 隐私与合规，以及首次隐私授权弹窗中均可打开。
- 随包和本仓库分发 `THIRD_PARTY_LICENSES.txt`，包含 Tesseract、Tesseract4Android、Leptonica、libjpeg（IJG）、libpng 以及本地 OCR 模型的许可证原文和署名。
- 本版本包含 3.0.8 的保存路径修复和模型组合；仍然不提供 API key。

## 3.0.8 更新

- 模型配置改为组合选择：
  - 中文：标准 / 高精度 / 不使用中文；
  - 英文：高精度英文模型，可直接勾选；
  - 数字专用：高精度数字/运算符二次识别，复用英文高精度模型并加白名单。
- **默认组合：中文标准 + 英文高精度 + 数字专用。**
- 设置和安装器都能选择这套组合；安装器会下载缺少的模型，下载完成后可在设置里切换。
- 完整包内置中文标准、中文高精度、英文高精度三个模型；安装器不含任何模型。
- **不提供 API key**：只使用本地 OCR 模型，不接入需要 API key 的云端模型。
  原因是 API key 会把屏幕消息发送到第三方接口，存在泄露屏幕内容的风险。
- OCR 引擎为 Tesseract 5.5.1（Tesseract4Android 4.9.0）。中英模型分别识别，
  多个结果按文字框重合、语言类型和置信度取信；数字专用只替换纯数字区域，
  不覆盖中英混排文字。
- 完整包、接入信息等保存直接写入系统「下载」根目录，不再建立交付子目录。
- 3.0.6 的安装器模型校验、深色界面反色 OCR 回退保留。
- 为保持安装器小于 5MB，引导视频重新压缩并抽帧核对过画质。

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

安装器（单独分发）不内置 OCR 模型。它通过 GitHub 公共 API 的 raw 媒体类型读取本仓库的
`latest.json`，按其中地址和 SHA-256 下载缺少的模型或完整 APK：

- `support`：标准中文模型（旧安装器兼容入口）。
- `supportModels.standard`：标准中文模型。
- `supportModels.best`：中文高精度模型。
- `supportModels.english`：英文高精度模型；数字专用也依赖这个文件。
- `full`：完整 APK。安装器里的“直接下载完整包”会下载它，保存到手机的
  「下载」，由你在文件管理器中打开安装。
- 每个支持文件都校验压缩包和原始模型的大小与 SHA-256。

本仓库没有安装器 APK；GitHub 上的直接下载永远是完整 APK。

## 校验

| 文件 | 字节数 | SHA-256 |
|---|---:|---|
| AITouch-3.2.0（用户包）.apk | 48220820 | `39cad18849f654828f90b8f6b0653711ce6f573a815d97c930b4679aa8576310` |
| aitouch-skill-v46.zip | 29905 | `503f4cceb369bb1e0b609aff932caeea932bccb9e7817d67de74a1c2c07b8c2e` |
| AITouch-3.2.0-修复说明.txt | 5131 | `f313703665afea6985909dee0b18e2afe057fb699610fcc23a811d64c09573be` |
| AITouch-3.1.0.apk | 48200340 | `2ba4a579c448d928213e53224fc66b9306a6b1f047e358f4606412f2f7cc6e0f` |
| AITouch-3.0.10.apk | 48183956 | `03c92787afd313c9d808104cbff889ea43e185f158912de7176c3b899ae391e1` |
| AITouch-3.0.9.apk | 48183956 | `9b5e730037ac07fa8bab2adf6ab3ce72397ea3cdaba98129e6408529e82bbfd2` |
| AITouch-3.0.8.apk | 48175687 | `43b1c62f38770e88c69b2334004ed0e547f2167ccd55197e6205b10658f8eeac` |
| AITouch-3.0.6.apk（旧版） | 23402901 | `2de4181366086e27d36b9d14607fceb16e67c19cad308e44866e12544458f503` |
| AITouch-3.0.5.apk（旧版） | 23398805 | `82ee23c7deb27c61ddd0aec848e3729adcc0f2402a942705ccc09d3d79cc0476` |
| AITouch-3.0.4.apk（旧版） | 23386439 | `d0392846f3bed3665e76500ad8bfcb1cedb576e1f2dbf4a5992e01ef6b69594b` |
| support/chi_sim.traineddata.gz | 18453672 | `eb689d28f0379f226d007fcd34dd30e1c16544ae375184b7d2850734c6dccda4` |
| chi_sim.traineddata（标准中文解压后） | 42089623 | `323ae74d4a2ff49e932dbb4d6282fe0e67ddfafda075ec85803ecd077207454c` |
| support/chi_sim_best.traineddata.gz | 11985177 | `9904bd2aa717491e82339c6fdb18d41b6dc63820ae76a833abe644fd981cf0f0` |
| chi_sim.traineddata（高精度中文解压后） | 13077423 | `4fef2d1306c8e87616d4d3e4c6c67faf5d44be3342290cf8f2f0f6e3aa7e735b` |
| support/eng_best.traineddata.gz | 12814534 | `522c3783ffe3dd6b80f4e8f3d5c3e2287b475fec8603c41229bb394d8cb4eff7` |
| eng.traineddata（英文高精度解压后） | 15400601 | `8280aed0782fe27257a68ea10fe7ef324ca0f8d85bd2fd145d1c2b560bcb66ba` |
| aitouch-skill-v45.zip | 28175 | `47006f31bb5e39968b720b618daed0e88e60f4f560783fbc33b940c340bd23c7` |
| AITouch-3.1.0-修复说明.txt | 7339 | `2dac0d73674393dc8e1caa490a0648c08c361cf304e57c6aeef1c9960e6dd50c` |
| THIRD_PARTY_LICENSES.txt | 23608 | `cb70dece7630aa5e494740d04f6d6bfd3ec302c05f911c0542776789c025979e` |

## 发布更新

更新版本时替换完整 APK，并同步更新 `latest.json` 里的版本号、文件大小与 SHA-256。
如果模型也变，更新 `support/` 并填写 `supportModels` 中对应模型的新 `id`、大小和哈希。
