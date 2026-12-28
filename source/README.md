# AITouch 公开技术源码 / Public technical source

本目录是 **AITouch 3.3.1 的部分技术源码**，与安装包发布在同一个仓库。
它不是完整 Android 工程，也**不能直接编译出完整 App**。

This directory is a **selected technical snapshot of AITouch 3.3.1**, published in
the same repository as the release APK. It is **not** a complete Android project
and is intentionally not buildable end-to-end.

## 目录结构 / Layout

```text
source/
  app/src/main/java/com/dsh/aitouch/   公开的 Java 技术源码
  native/                              C++17 帮助程序、测试与构建文件
  skill/aitouch-skill/                 当前 v47 扩展的说明和启动器
  tools/package_native_skill.py        打包 native 扩展的脚本
```

## 已公开 / Included

| 模块 / Module | 内容 / Contents |
|---|---|
| `Nodes.java` | 无障碍节点树遍历、精简与控件查找 |
| `Ocr.java` | 本地 Tesseract OCR、中英/数字结果融合 |
| `CaptureService.java` | MediaProjection 屏幕采集 |
| `Support*.java` | OCR 模型下载、8 线程 Range 下载、长度/SHA-256 校验、10:00 定时下载与前台保活 |
| `Updater.java` | 应用内更新核心：ETag 条件清单、版本比较、完整包缓存复用、SHA-256/签名校验、系统安装器 |
| `UpdateActivity.java` | 完整更新页：首页/设置入口后的检查、版本说明、下载进度、安装权限、取消与重试 |
| `UpdateInstallReceiver.java` | 接收 PackageInstaller 会话状态并打开系统确认页 |
| `A11yService.partial.java` | 无障碍服务技术节选：窗口读取、原生截图、节点快照、手势注入；安全闸门已删减 |
| `native/` | C++17 编写的 v47 帮助程序、帮助文本与模拟接口测试 |
| `skill/`、`tools/` | v47 扩展说明、启动器和打包脚本 |

`native/` 是公开扩展的客户端侧源码，不含 AITouch 应用侧的服务端式授权判定、
管理员密码、签名密钥或绕过逻辑。

`native/` is the client side of the public extension. It does not contain the
AITouch-side authorization gates, admin password, signing keys or bypass logic.

## 有意删减 / Intentionally omitted

以下安全相关实现不公开：

**Security-relevant code is not published**, including:

- 连接授权、会话/心跳/15 分钟授权；`Guard`、`AuthState`、`CallerAuth`
- 配对、8 位验证码、点阵授权、调用方确认和授权卡；`Pair*`、`DotAuth`、
  `ConsentOverlay`、`CallerConfirmOverlay`、`RelaxPromptOverlay`
- 免确认/宽松模式、冷却、应用访问白名单/黑名单、敏感页保护、ADB 防护、审计
- 管理员验证、管理员专属钩子、内置用户包安装通道
- token/凭据存储、签名配置、密钥库和 vault 相关内容
- 本机 HTTP 接口服务及其鉴权入口；`HttpServer`、`ApiService`、`LocalBridge`
- 主界面与悬浮层中直接承载上述安全/授权交互的部分；`MainActivity`、
  `OverlayManager`、`GuideActivity`

还有少量与安全层耦合、或对独立阅读价值不大的 UI/胶水代码没有放入本快照。
这是“技术参考子集”，不是完整安装包的源码镜像。

Some additional UI/glue files are not included either because they are tightly
coupled to the omitted security layer or add little value as standalone reading.
This is a technical reference subset, not a source mirror of the complete APK.

## 为什么删减 / Why the source is reduced

AITouch 能读取屏幕、读取无障碍节点并注入点触手势，因此授权、配对、调用方确认、
目标窗口限制和敏感页面保护是产品的安全底线。公开这些判定与绕过防护的实现，
会降低用户设备上这些保护的有效性。我们选择公开通用的技术/性能代码，保留安全边界；
**这不是为了设置付费门槛**。正式安装包保持免费，不设付费功能。

AITouch can read the screen, inspect accessibility nodes and inject touch
gestures. Authorization, pairing, caller confirmation, target-window checks and
sensitive-page protection are therefore the safety boundary of the product.
Publishing those decision and anti-bypass implementations would weaken those
protections on users' devices. We publish the general technical/performance
code and keep the security boundary private. **This is not a paywall**; the
official APK is free of charge and has no paid-only features.

## 可编译性 / Buildability

Java 文件引用了未公开的类（例如 `Cfg`、`Guard`、`MainActivity`、
`AdminHooks`、`OverlayManager`）和本应用的资源；`A11yService.partial.java`
也故意只保留了技术节选。因此 **Java 部分不能独立编译或运行**。

The Java files reference classes that are not published (for example `Cfg`,
`Guard`, `MainActivity`, `AdminHooks`, `OverlayManager`) and app resources.
`A11yService.partial.java` is deliberately only a technical excerpt. The Java
part therefore **cannot be built or run on its own**.

`native/` 是完整可构建的组件：

```sh
cd source/native
make test
```

该目标需要本机 `g++`、`python3`，以及（需要交叉架构二进制时）对应的
`aarch64-linux-gnu-g++` 或 `x86_64-linux-gnu-g++`。测试中的 token 都是假值。

`native/` is the complete buildable component. It needs `g++` and `python3`;
cross-compilers are required for the non-host architecture. The tokens in the
tests are fake values.

构建产物可复制到 `skill/aitouch-skill/` 后用
`python3 tools/package_native_skill.py` 重新打包 v47 扩展。

## 版本 / Version

本目录从 **3.3.0** 开始公开，不补旧版本的源码；3.3.1 已同步更新页修复代码。更新包与清单同步发布在仓库根目录。
The public source starts at **3.3.0**; older source versions are not backfilled. 3.3.1 includes the revised update page.
The release package and manifest are published at the repository root.

## 许可与安全 / License and security

公开源码按仓库根目录的 [LICENSE](../LICENSE)（Apache-2.0）授权；第三方组件许可见
[THIRD_PARTY_LICENSES.txt](../THIRD_PARTY_LICENSES.txt)。安全边界和漏洞报告方式见
[SECURITY.md](../SECURITY.md)。

The published source is licensed under the repository-level
[LICENSE](../LICENSE) (Apache-2.0). Third-party notices are in
[THIRD_PARTY_LICENSES.txt](../THIRD_PARTY_LICENSES.txt). See
[SECURITY.md](../SECURITY.md) for the security boundary and reporting process.
