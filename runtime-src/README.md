# 运行时 sidecar 源码快照

`sidecar/` 中的 Python 文件摘自原 `build/libs/mcduel-1.1.1.jar` 内嵌的 `assets/mcduel/runtime/mcduel-runtime.zip`，用于公开说明世界内对局引擎的 Python 侧实现。

## 范围

- 包含原运行时 `sidecar/*.py`（22 个 Python 文件）。
- **不包含** `ocgcore.dll`、`sqlite3.dll`、便携 Python、Pillow、字体、YGOPro2 的脚本/配置/纹理、样本卡组或任何卡图。
- **不包含** 原运行时的启动脚本和原机专用的 README；它们指向原开发机路径，不适合直接公开。
- 为保护原开发环境，`botcore.py`、`engine.py`、`verify_observer_frames.py` 中硬编码的本机 YGOPro2 绝对路径已替换为相对路径 `ygopro2`，其他与 Windows 字体目录相关的通用系统路径保持不变。这些快照不是重新构建的运行时归档，也不参与普通 `gradlew build`。

## 与主源码的关系

新版的 `world_bridge.py`、`duel_ui.py`、`token_rules.py`、`pendulum_watch.lua` 与 `tokens.json` 已位于 `src/main/resources/mcduel/`，会由 Gradle 正常打进模组并在运行时覆盖旧 sidecar 中对应文件。其余通用逻辑（`engine.py`、`game.py`、`host.py`、`host_pvp.py`、`render_direct.py` 等）仍需要完整的、经过授权的运行时归档才能运行。

## 许可证

这些文件是 MCDUEL 项目源码的一部分，按 GPL-2.0-only 发布。运行时可能加载或调用第三方组件时，第三方组件仍分别适用其原许可证，详见上一级 [NOTICE.md](../NOTICE.md)。

