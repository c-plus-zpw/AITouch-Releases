# Security / 安全

## 部分源码公开的边界 / Boundary of the public source release

AITouch 是屏幕读取与触控自动化工具。公开仓库只包含技术/性能相关的源码子集；
以下安全相关实现不公开：

**AITouch is a screen-reading and touch-automation tool.** The public repository
contains only a technical/performance source subset. These security-relevant
implementations are intentionally not published:

- 连接授权、会话、心跳与最长操作时间
- 配对、8 位验证码、点阵授权、调用方确认、授权卡
- 宽松/免确认模式、冷却、应用访问白名单/黑名单、敏感页保护、ADB 调试防护、审计
- 管理员验证、管理员专属钩子、内置用户包安装通道
- token/凭据与签名密钥、密钥库、vault、安装器签名配置
- 本机 HTTP 接口服务及其鉴权/敏感页检查
- 主界面、悬浮层、引导页中直接承载上述安全交互的代码

还有少量与安全层耦合或无法独立运行的 UI/胶水代码没有放入公开快照。
公开源码不能编译出完整 App，也没有包含管理员包或安装器的构建入口。

Some UI/glue code is not included because it is coupled to the omitted security
layer. The public tree cannot build the complete app and contains no admin-package
or installer build entry point.

## 为什么删减 / Why these parts are omitted

这些模块决定外部调用是否被允许、用户是否确认、目标窗口是否合法、哪些页面
必须阻断，以及管理员/安装流程如何验证。公开这些实现会降低用户设备上的保护。
删减是安全边界，不是收费策略；正式 App 不设付费功能。

These modules decide whether an external caller is allowed, whether the user
confirmed an action, whether the target window is legitimate, which pages must
be blocked, and how admin/install flows are verified. Publishing them would
weaken protection on users' devices. The omissions are a security boundary,
not a monetization choice; the official app has no paid-only features.

## 报告漏洞 / Reporting a vulnerability

请不要在公开 issue 中贴出可绕过授权的细节、真实 token、管理员密码、设备信息或
录屏/截图中的敏感内容。请使用本仓库 GitHub 页面的 **Security → Report a
vulnerability** 私密报告，并附上复现步骤、版本号和影响范围。

Please do not post authorization-bypass details, real tokens, admin passwords,
device identifiers, or sensitive screen content in a public issue. Use
**Security → Report a vulnerability** on this GitHub repository for a private
report, including reproduction steps, version and impact.

## 测试声明 / Testing statement

公开源码和测试仅用于技术学习与研究。不要在未获本人同意的设备上使用自动化控制；
不要用本仓库绕过任何授权、验证码、锁屏或应用访问限制。仓库不保证公开子集可
编译出与官方 APK 相同的应用。

The public source and tests are for technical study and research. Do not use
automation on a device without its owner's consent. Do not use this repository
to bypass authorization, verification codes, the lock screen or app-access
restrictions. The public subset is not guaranteed to build an application
equivalent to the official APK.
