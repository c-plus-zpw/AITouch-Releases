# aitouch native helper

给「AI 触控」扩展用的 C++17 帮助程序与兼容命令层。

- `help` 子命令只输出引导文本，不访问手机、不调用接口；它把原来的长规范按场景内置，按需输出。
- 原有手机操作命令仍保留（`begin` / `nodes` / `tap` / `open` / `pair` 等），供现有调用继续使用。
- 二进制是静态链接的 Linux 程序；扩展包按 `uname -m` 在 aarch64 / x86_64 之间选择。
- 扩展包里只放 `SKILL.md`、`aitouch` 启动器和两份二进制。帮助分片已内置进程序；旧的长 SKILL 和 Python 客户端不再塞进扩展，避免 Amo 把全部帮助一次性读完。

## 构建与测试

依赖：`g++`（本机架构）；交叉编译另一架构需要对应的 `*-linux-gnu-g++`。

```sh
make            # 生成 build/aitouch-aarch64 与 build/aitouch-x86_64
make test       # 用模拟手机接口跑 tests/test_aitouch.py
```

模拟接口测试覆盖帮助、错误三合一、`help 2` 长短限制、节点精简/mini/reuse、`begin` 合并状态、配对保存且不打印令牌、基础旧命令和网络失败。

## 打包

先在 `source/` 目录下把两份二进制复制到 `skill/aitouch-skill/`，再执行：

```sh
python3 tools/package_native_skill.py
```

产物是 `dist/aitouch-skill-v47.zip` 和同字节的 `.txt`。

## 状态与兼容

- 配置文件沿用 `AITOUCH_CONFIG`、`./relay.json`、`~/.config/aitouch/relay.json`；令牌和配对文件格式与旧 Python 客户端一致。
- `AITOUCH_STATE_DIR` 可覆盖状态目录；未设置时使用 `~/.config/aitouch` 和 `/tmp/aitouch`。
- `AITOUCH_REUSE_MS` 控制 `nodes --reuse` 的新鲜度窗口（默认 30 秒）。
- 手机操作接口仍要求 AITouch 可访问；`help` 本身离线。当前版本不支持中继/TLS，中继已在服务端关闭。
- 当前版本没有自动 `run` 流程执行器；`help` 只给下一步，不自动替调用方做决定。
