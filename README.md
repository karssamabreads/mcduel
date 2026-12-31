# MCDUEL

在 Minecraft 世界中进行的游戏王卡牌决斗模组：把决斗桌、卡组、收藏、开包和场边观战带进同一个世界。

> 当前版本：**1.1.2（开发中）**。规则引擎来自独立的 YGOPro 系核心，模组本身负责 Minecraft 侧的玩法、界面、网络与表现层。

## 主要特性

- **同世界决斗**：使用决斗盘邀战，在共享世界中完成对局；支持公开卡查看、连锁展示、座位检视与场边观战。
- **收藏与构筑**：卡牌收藏、卡组编辑、卡牌物品化、预组盒、奖励与决斗者信息终端。
- **开卡与展示**：卡包、卡盒、稀有度与开包表现；多种决斗盘外观、模型、音效和粒子特效。
- **卡池可扩展**：卡名、卡图、规则数据库与 Lua 脚本由 `config/mcduel/cards` 下的外部卡包提供，卡包同时决定可使用的规则卡池。

## 运行环境

| 项目 | 要求 |
| --- | --- |
| Minecraft | 1.21.1 |
| 模组加载器 | NeoForge 21.1.x（源码编译目标为 21.1.244） |
| Java | 21 |
| 可选依赖 | Curios 9.6.1+1.21.1（仅用于副手/饰品栏兼容，不要求必需安装） |
| 规则主机 | Windows x64；对局引擎只会在 Windows x64 服务端启动 |

未安装兼容卡包时，模组无法开始规则对局。仓库**不附带**受版权保护的卡图、卡名表、卡片脚本或 `cards.cdb`；请只使用你有权使用的数据。

## 从源码构建

需要 JDK 21，并确保 `JAVA_HOME` 指向它。首次构建需要联网下载 Gradle、NeoForge 和 Curios 依赖。

```powershell
git clone https://github.com/karssamabreads/mcduel.git
cd mcduel
.\gradlew.bat build
```

Linux / macOS：

```bash
./gradlew build
```

普通源码构建可以完成编译与模组打包，但**不包含**内嵌的对局运行时，因此这份产物不能直接用来开局。要生成可运行的完整 JAR，需要将你有权使用的 `mcduel-runtime.zip` 放到：

```text
src/main/resources/assets/mcduel/runtime/mcduel-runtime.zip
```

然后再执行构建。该归档必须含有 `mcduel-runtime/` 顶层目录、Windows x64 规则引擎 `ocgcore.dll`、基础 Lua 脚本、Python 运行时及 Python sidecar。本仓库的 `.gitignore` 会忽略这份二进制归档，避免误把第三方二进制或未核实授权的素材推送到 GitHub。

## 许可证与第三方组件

本项目源代码以 **GNU General Public License v2.0 only（GPL-2.0-only）** 发布，详见 [LICENSE](LICENSE)。选择该许可证是为了与所集成的 YGOPro 系 Nanahira/Koishi 核心的 GPL-2.0-only 许可保持一致。

仓库不包含原压缩包中的内嵌运行时二进制、已编译 JAR、旧工程备份或带第三方卡片美术的预览截图。第三方组件、其许可证文本及不再分发的原因见 [NOTICE.md](NOTICE.md) 和 [`third_party/`](third_party/)。

- `runtime-src/sidecar/` 是从原内嵌运行时中摘出的 Python sidecar 源码快照，便于审阅和二次开发；为保护原开发环境，已移除本机绝对路径。它不是可直接打包的完整运行时，详见 [runtime-src/README.md](runtime-src/README.md)。
- YGOPro 核心、基础脚本、Python、Pillow 等第三方组件仍受各自许可证约束。
- 游戏王相关名称、商标、卡图、卡文、脚本与数据库的权利属于各自权利人；本项目与 Konami、YGOPro、NeoForge 或 Curios 的维护者没有隶属或背书关系。

本说明不是法律意见；公开分发二进制或卡包前，请自行确认所有随附内容的再分发权限。

## 仓库结构

```text
mcduel/
├─ src/main/java/            NeoForge 模组 Java 源码
├─ src/main/resources/       模型、纹理、音效、语言、着色器与 Python 集成
├─ src/test/                 Java/Python 测试
├─ tests/                    协议、世界桥接与界面测试脚本
├─ runtime-src/sidecar/      内嵌运行时 sidecar 源码快照（已去除本机路径）
├─ third_party/              第三方许可证文本
├─ build.gradle              Gradle + NeoForge ModDev 构建配置
└─ gradle/ + gradlew*        Gradle Wrapper
```

## 验证

```powershell
.\gradlew.bat check
```

该任务包含 Java 编译、规则表检查与连接特效检查。`tests/` 下的部分脚本依赖游戏实例、运行时或实际卡包，不能在纯源码环境中单独运行。

## 作者与致谢

- 原项目作者：`wx_175773`（GitHub：[@karssamabreads](https://github.com/karssamabreads)）
- 制作工具：AutoMods
- 规则核心：YGOPro / [purerosefallen/ygopro-core](https://github.com/purerosefallen/ygopro-core) 及其贡献者
- 其他第三方组件见 [NOTICE.md](NOTICE.md)

