# Foldable Assistant · 折叠屏助手

> 独立 Android 物理折叠屏工具，让内外屏协同工作，并支持外屏控制内屏。

**Android · 物理折叠屏 · Shizuku**

[功能规范](docs/FUNCTIONAL-REQUIREMENTS.md) · [前端规范](docs/FRONTEND-DESIGN.md) · [全部文档](docs/README.md) · [示例预览](docs/examples/README.md)

## 产品范围

| 能力领域     | 功能范围（需求）                   |
| ------------ | ---------------------------------- |
| 授权与会话   | Shizuku、明确权限、显式启动与停止  |
| 内外屏协同   | 物理内外屏、姿态、息屏协同         |
| 外屏应用     | 应用识别、外屏全屏适配与名单       |
| 触控转发     | 外屏控制内屏、多点、坐标映射       |
| 诊断与可靠性 | 真实状态、异常原因、恢复与资源释放 |


## 文档导航

| 文档                                               | 内容与用途                                   |
| -------------------------------------------------- | -------------------------------------------- |
| [功能规范](docs/FUNCTIONAL-REQUIREMENTS.md)        | 独立功能合同：需求、约束、输入输出与验收条件 |
| [前端设计规范](docs/FRONTEND-DESIGN.md)            | 通用视觉与交互偏好；不增加、删减功能         |
| [功能毛坯示例](docs/examples/functional/README.md) | 不约束正式 UI 的能力层级与模拟操作           |
| [前端组件示例](docs/examples/frontend/README.md)   | 通用组件的实际渲染截图和交互样例             |
| [完整文档索引](docs/README.md)                     | 工程资料、历史决策及发布记录                 |

> 功能规范与前端规范是两份独立交付合同，可分别交给不同实现者使用。工程文档、部署资料与历史记录不构成第三套现行产品规范。遇到冲突，以对应类别的现行规范为准，且不能降低安全与授权边界。

## 示例预览

**功能毛坯**：仅展示功能层级与模拟数据，并非当前正式 UI 或上线结果。

<a href="docs/examples/functional/README.md"><img src="docs/examples/functional/overview.png" alt="Foldable Assistant · 折叠屏助手 功能层级毛坯" width="880"></a>

**通用前端**：与产品无关的组件设计示例。

| 桌面 · 浅色 | 移动 · 深色 |
| :---: | :---: |
| <a href="docs/examples/frontend/README.md"><img src="docs/examples/frontend/desktop-light.png" alt="桌面浅色组件" width="610"></a> | <a href="docs/examples/frontend/README.md"><img src="docs/examples/frontend/mobile-dark.png" alt="移动深色组件" width="220"></a> |

## 基线与维护状态

| 类型 | 版本与验证范围 |
| --- | --- |
| 已验证升级 | 2.4.47（版本号 131）已通过同签名覆盖及横竖屏 UI 检查 |
| 早期已装基线 | 2.4.39（123）；2.4.42（126）于 2026-12-25 14:55（UTC+08:00）同签名覆盖并通过前端检查；2.4.46（130）于 2026-12-26 已安装并完成前端验收 |
| 历史候选 | 2.4.40、2.4.41（125）未确认安装 |
| 尚未验证 | 物理折叠、外屏触控、屏幕服务行为和实际帧率；未发布公开 APK |

详见 [历史基线](docs/BASELINE.md) 与 [发布记录](docs/CHANGELOG.md)。包名为 `com.bliss.headless.rustpreview`。

本项目仅面向物理折叠屏，不包含 Watching Dot 后端、虚拟屏查看器、通知转发、网络服务、聊天、文件互传、通用 Shell。显式启动折叠会话所需的 Android 普通前台通知属于既有功能。

## 工程与构建

React Native 0.89 / React 19.3 / TypeScript 原生 UI，Android Java 原生模块与 Rust 屏幕策略核心。保留既有 Shizuku 交互和屏幕权限，不使用 WebView。

### 环境准备

| 依赖 | 版本或要求 |
| --- | --- |
| JDK | 17 |
| Android SDK | Platform / Build Tools 37 |
| Android NDK | `28.2.13676358` |
| JavaScript | Node、pnpm |
| Rust | 安装 Rust，并添加 `aarch64-linux-android` 目标 |

设置 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT`；可选设置 `ANDROID_NDK_HOME` 为选定 NDK。构建与测试不需要设备连接及签名凭据。

### Windows PowerShell

```powershell
rustup target add aarch64-linux-android
pnpm install --frozen-lockfile --ignore-scripts
pnpm exec tsc --noEmit
pnpm exec jest --runInBand --testTimeout 15000
pwsh -File scripts/build-native-core.ps1
cd android
.\gradlew.bat :app:assembleRelease -PreactNativeArchitectures=arm64-v8a
```

原生构建从 `rust/` 生成 Rust 静态库及 JNI 动态库，产物 `android/app/src/main/jniLibs/arm64-v8a/libflip_screen_core.so` 不提交。Release 为未签名候选；验收后使用仓库外的签名方案。Debug 使用独立应用 ID 后缀 `.screenrnqa`，不能作为覆盖升级。

普通构建使用官方 Gradle 仓库及锁定的 JavaScript 依赖。已验证的全新 Ubuntu CI 构建使用指定 SDK/NDK 编译 Rust/JNI 和未签名 arm64 包；工作流仅手动触发，须明确确认免费计算资源，默认不保留产物。离线构建需要精确依赖缓存，已组装 APK 无需 Metro。

## 验收与发布限制

- 应用初始化不执行特权折叠/Shizuku 操作；必须显式开始或停止会话。
- 2.4.42 独立真机显示器已验证系统/浅色/深色外观、快捷导航、滚动、刷新及诊断区域；原应用数据、授权及权限保留，外观恢复为跟随系统。
- 上述真实物理折叠、外屏触控、屏幕服务及帧率不以视觉验收替代。不得通过卸载已安装版本规避签名校验。
- 仓库从独立历史开始；第三方署名见 LICENSE / NOTICE。APK、签名密钥、用户/设备配置、私网配置、编译产物及本地缓存不提交。
