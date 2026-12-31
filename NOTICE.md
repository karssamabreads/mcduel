# NOTICE — 第三方组件与版权说明

MCDUEL  
Copyright (C) 2026 MCDUEL contributors  
Original author: wx_175773 (@karssamabreads)  
SPDX-License-Identifier: GPL-2.0-only

本项目的原创源代码以 GPL-2.0-only 发布。下列第三方组件不因收入本仓库而改变其原有许可证；相应许可证文本在 `third_party/` 中保留。

## 与原压缩包的关系

原 `mcduel (1).zip` 除源码外还含有内嵌运行时归档、已编译 JAR、旧工程备份与预览截图。它们**没有被原样提交到本仓库**。原内嵌运行时的说明文件明确提示：其中来自本机 YGOPro2 的核心与部分素材仅供本机演示/自用，公开分发前需要确认授权或替换。

为避免将未经核实的二进制和素材直接公开再分发，本仓库只发布项目原创源码、许可证文本以及去除本机路径后的 sidecar 源码快照。要制作可运行的 JAR，请自上而下确认规则核心、基础脚本、字体、样本卡组、纹理和 Python/Pillow 的再分发条件，并自行提供 `src/main/resources/assets/mcduel/runtime/mcduel-runtime.zip`。

## 主要第三方组件

| 组件 | 版本 / 来源 | 许可证 | 在本仓库中的状态 |
| --- | --- | --- | --- |
| ygopro-core（Nanahira / Koishi 分支） | <https://github.com/purerosefallen/ygopro-core>，上游为 Fluorohydride/ygopro-core | GPL-2.0-only | 规则核心 `ocgcore.dll` 只在原内嵌运行时/JAR 中；本仓库不含二进制，附许可证文本 `third_party/ygopro-core/LICENSE` |
| YGOPro 基础卡片脚本 | `constant.lua`、`procedure.lua`、`utility.lua` 等，随 YGOPro2 数据提供 | GPL-2.0（以随附 LICENSE 为准） | 本仓库不含脚本副本，附许可证文本 `third_party/ygopro-scripts/LICENSE` |
| Python | 3.10.8，原内嵌运行时自带便携版 | PSF License | 本仓库不含 Python 二进制，附 `third_party/python/LICENSE.txt` |
| Pillow | 12.3.0，原内嵌运行时 sidecar 的 `_pydeps` | HPND | 本仓库不含 Pillow 二进制，附 `third_party/pillow/LICENSE` |
| SQLite | YGOPro2 同目录的 `sqlite3.dll` | Public Domain | 本仓库不含二进制；<https://www.sqlite.org/copyright.html> |
| Lua | 5.4，静态链接在规则核心中 | MIT | 本仓库不含 Lua 二进制；<https://www.lua.org/license.html> |
| Curios | 9.6.1+1.21.1，可选集成，仅 `compileOnly` | 其上游许可证 | 不打包；由 Gradle 从 `maven.theillusivec4.top` 获取 |
| Minecraft / NeoForge / Mojang 映射 | 运行环境与构建依赖 | 各自上游许可证 | 不随本仓库再分发 |

上表基于原压缩包内 `README-runtime.txt`、许可证文件、项目交接文档以及上游仓库的公开许可证信息整理。它不是对版权归属或衍生作品范围的最终法律判断。

## 卡牌数据与游戏王相关素材

- 卡名、卡文、卡图、卡片脚本、`cards.cdb` 等属于 Konami 和/或各脚本、翻译、图像作者，**不在本项目 GPL-2.0-only 授权范围内**，也没有随本源码仓库发布。
- 玩家导入的卡包由玩家自行准备并承担相应授权责任。
- 仓库中的 Java/Python 代码、模型、着色器、合成音效与程序生成素材为项目原创贡献；如个别文件含第三方内容，以该文件自身标注为准。
- “游戏王 / Yu-Gi-Oh!”及相关名称与角色是各自权利人的商标或作品。本项目是非官方粉丝项目，与 Konami、YGOPro、NeoForge、Curios 的维护者无隶属、合作或背书关系。

## 原始资料

- 上游核心许可证：<https://github.com/purerosefallen/ygopro-core/blob/master/LICENSE>
- Pillow 许可证：<https://github.com/python-pillow/Pillow/blob/main/LICENSE>
- Python 许可证：<https://docs.python.org/3/license.html>

若你是权利人并认为仓库中的某个文件不应被公开，请通过仓库 Issues 联系维护者删除或替换。

