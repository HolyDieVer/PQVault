# PQVault

[English](README.md) · [Українська](README.uk.md) · [Español](README.es.md) · [中文](README.zh.md)

一款离线 Android 密码保险库原型，使用 Kotlin/Jetpack Compose 构建界面，
通过 JNI 连接 Rust 密码学核心。

**本原型未经审计，仅限使用合成测试数据。在完成独立安全审计之前，请勿存储真实密码。**

## 当前版本

Android **0.6.4-biometric-fix-prototype**，`versionCode=11`。支持 Android 26 及以上版本，
以及 arm64-v8a、armeabi-v7a、x86 和 x86_64 架构（提供通用 APK 和各 ABI 专用 APK）；
编译和目标 SDK 均为 35。发布构建使用 R8 和资源缩减。

此开发构建修正了生物识别密钥策略的验证，添加了安全的失败阶段诊断和更简短的消息，
并移除了单独导出备份的流程。使用文件管理器复制已保存的 `.pqv` 文件，
然后通过 **Відкрити файл**（“打开文件”）打开。保存失败后的恢复功能仍然可用。

应用支持：

- 通过 Android 存储访问框架（SAF）创建和打开加密的 `.pqv` 文件，
  也可以打开旧的应用私有保险库。
- 使用主密码解锁、搜索、查看、添加、编辑和删除条目，按类别分组，
  使用离线矢量图标以及浅色和深色主题。
- 后台自动锁定：默认 30 秒，可设为 0–300 秒；设为 0 时立即锁定。
  手动锁定会立即生效。
- 临时显示密码、复制隐藏密码并为剪贴板添加敏感内容标记，
  以及在 30 秒后尽力清除剪贴板，但不保证清除成功。
- 使用原生密码生成器、验证加密保存结果，以及在保存失败后恢复数据。

应用界面为乌克兰语。无需账户、强制网络连接或云服务。开发源码添加了
Android 30 及以上版本的可选生物识别解锁功能；Keystore 与实际设备是否接受该配置
仍未得到确认。应用没有 INTERNET 权限。用户选择的 SAF 提供程序可能自行远程存储文档。

## 本地保护与会话密钥

本地 `.pqv` 保护采用 **Argon2id → KEK → 随机 DEK → AES-256-GCM**。
默认 KDF 参数为 64 MiB 内存、3 次迭代、1 路并行。文件解析和 KDF 开销均设有上限；
两层文件头（包括载荷长度）均经过认证。本地格式 **v1 使用 KEM=0 和 signature=0**。

已解锁的 Rust 会话保存解密后的模型和工作 KEK，以及对应的盐和 KDF 上下文，
不再长期保留主密码副本。每次保存都会生成新的临时 DEK 和新的 nonce，
并重建两层 AAD。会话保存沿用原始盐和 KDF 参数。打开旧保险库不会自动重写或迁移它。

KEK 仍是敏感秘密，在对应上下文中等同于密码。移除已存储的密码无法保护解锁后的内存，
使其免受已被攻破的操作系统或具有 root 权限的攻击者影响。缓冲区清除只能尽力而为；
平台字符串、输入法（IME）数据和临时副本可能仍然存在。未使用的辅助 Keystore
配置流程已被移除。独立的生物识别路径使用本地加密的 KEK 槽位，
并采用新的 Keystore 密钥，要求每次使用都通过强生物识别认证。
每次启用或重新配置都必须重新验证主密码；新增生物识别信息会使旧密钥失效。
该槽位不包含在可移植导出文件或 Android 备份中。
参见[生物识别格式](docs/BIOMETRIC_FORMAT.md)和
[设备手动检查](docs/BIOMETRIC_DEVICE_CHECKS.md)。此策略仍需在真实设备上确认。

## 备份与手机丢失

完成 **Зберегти**（“保存”）后，使用文件管理器将选定的 `.pqv` 文件复制到独立位置。
编辑器中尚未保存的内容不会包含在已保存的文件中。应用没有单独的备份按钮或选择器，
也不会为此保留快照。如果保存失败，仍可使用待保存版本和上一版本的加密暂存文件，
以及恢复副本导出功能。恢复需要一个独立的空目标，并通过回读验证；
原始的待恢复副本会被保留。恢复的文件只有通过密码、AEAD 和模型检查后才会被接受；
当前文件不会被覆盖。SAF 不对所有提供程序保证原子写入或取消操作；
已经开始的提供程序写入可能在锁定后才完成。

**只保存在同一部手机上的备份无法防范该手机丢失。** 请保留独立的文件副本及其主密码。
在另一台兼容设备上，通过 **Відкрити файл**（“打开文件”）打开文件。
不需要旧手机的 Keystore。目前无法恢复遗忘的主密码。即使当前保险库的密码已更改，
旧快照仍需要创建该快照时使用的密码。

## 后量子功能范围

Rust/JNI 库实现了最终版 **ML-KEM-768** 和 **ML-DSA-65**，用于向接收方传输保险库。
已检查来自 NIST 最终测试向量的 135 个独立用例。这不代表 FIPS 认证或独立审计。

目前没有完整的面向用户的身份、密钥管理或共享流程。ML-KEM 不属于本地密码保护的
`.pqv` 格式，项目也不声称整个应用都具有后量子保护。

使用所有者密钥的个人备份**仅为提案**：
[个人 PQC 备份规范](docs/PERSONAL_PQC_BACKUP_SPEC.md)。
该提案涵盖独立的私钥备份和手机丢失后的恢复；此 APK 未实现新的归档格式，
也未实现绕过主密码的功能。

## 构建与测试

开发主机是在 Oma Launcher 中通过 proot 运行的 Arch Linux ARM，
未使用 systemd、Docker，也未配置内核/binfmt。构建脚本使用原生 ARM Clang，
搭配官方 Android NDK sysroot，并在需要时使用隔离的 QEMU 工具；
不会用 x86 二进制文件替换 ARM 系统库。

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

按[开发说明](docs/DEVELOPMENT.md)准备指定版本的工具。
发布输出：`android/app/build/outputs/apk/release/app-universal-release.apk`，
以及同一目录下的 `app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk`。
调试版通用输出：`android/app/build/outputs/apk/debug/app-universal-debug.apk`。
已发布构建：[GitHub Releases](https://github.com/HolyDieVer/PQVault/releases)。

0.6.4 开发验证涵盖 77 项 Rust 测试、在开发主机上实际执行的 JVM/JNI 冒烟测试，
以及在调试版和发布版各自 classpath 上执行的 89 个独立 JVM 场景。
每个优化后的发布 APK 都保留了 15 个 JNI 签名/导出、15 条显式字节数组清除路径、
所有预期的 ABI/ELF 对齐检查、ViewModel 工厂和原样的 ISC 声明；
五个损坏的 DEX 变体均被拒绝。调试版和发布版 lint 检查均无错误。

**Android 仪器化测试仅完成编译，尚未在设备上执行，优化后的 APK 也尚未在设备上运行。**
JVM 类文件检查和静态 DEX 检查不等于设备执行，也不能证明物理清除。
历史发布验证记录：[0.6.3 报告](docs/APK_0.6.3_VERIFICATION.md)。
当前缺陷修复验证记录：[生物识别修复报告](docs/BIOMETRIC_BUGFIX_VERIFICATION.md)。

## 仓库结构

[本地 SonarQube 审查](docs/LOCAL_SONAR_REVIEW.md)记录了代码修复、
明确审查过的发现和已测试的限制，未使用云端分析。
[云端工作流](docs/SONARQUBE.md)已配置；记录中的主分支分析仍对应较早的修订。
这些生物识别/Sonar 修复需要针对已发布的修正提交重新分析。
未导入覆盖率报告；通过质量门禁不代表安全审计。参见
[当前验证](docs/BIOMETRIC_VERIFICATION.md)。

| 目录 | 用途 |
|---|---|
| `crates/pqvault-core` | 条目、类别、增删改查和密码生成 |
| `crates/pqvault-crypto` | Argon2id、AES-256-GCM 和秘密密钥的所有权管理 |
| `crates/pqvault-format` | 具有大小和开销限制、经过认证的本地 v1 格式 |
| `crates/pqvault-pqc` | 使用 ML-KEM/ML-DSA 向接收方传输 |
| `crates/pqvault-kdbx` | 迁移，并明确报告兼容性和数据损失 |
| `crates/pqvault-ffi` | 原生会话和 JNI 边界 |
| `android` | Kotlin、Jetpack Compose 和 Material 3 应用 |
| `scripts`, `tests`, `docs` | 构建/验证、合成测试数据和规范 |

依赖版本已固定：Rust 1.94.0；Gradle 8.11.1；AGP 8.9.2；Kotlin 2.1.20；
SDK 35/NDK r27d；`argon2` 0.5.3、`aes-gcm` 0.10.3、`ml-kem` 0.3.4、
`ml-dsa` 0.1.2、`hkdf` 0.12.4、`sha2` 0.10.9、`zeroize` 1.8.2、
`keepass` 0.18.5。锁文件和验证元数据纳入版本控制。
项目不声称 APK 可以逐位重现。当前原型 APK 使用开发签名；
私有签名密钥和本地保险库不会公开。0.6.3 版本使用与 GitHub 0.6.2 相同的开发签名，
因此可从该构建直接覆盖升级。它与此前在手机上构建的 0.6.1 APK 使用的签名不同。
Android 无法在这些不同证书之间直接覆盖升级。切换构建前，
请保留经过验证的外部加密备份及其主密码；卸载会删除应用私有的保险库和恢复数据。

## 文档与限制

- [架构](docs/ARCHITECTURE.md)、[威胁模型](docs/THREAT_MODEL.md)、
  [密码学规范](docs/CRYPTO_SPEC.md)。
- [文件存储与恢复](docs/FILE_STORAGE.md)、
  [工作密钥设计](docs/LOCAL_BACKUP_AND_KEYS.md)。
- [自动锁定](docs/AUTO_LOCK.md)、[密码工具](docs/PASSWORD_TOOLS.md)、
  [图标许可证](docs/ICON_LICENSES.md)、[R8](docs/R8.md)。
- [界面动效](docs/UI_MOTION.md)：自 0.6.3 起包含的动画及其安全约束。
- [KDBX 兼容性](docs/KDBX_COMPATIBILITY.md)、
  [PQC 依赖与测试向量](docs/PQC_DEPENDENCIES.md)。
- [安全说明](docs/HOW_IT_WORKS_AND_SECURITY_RU.md)。

目前无法防范用较旧的真实保险库进行回滚。提供程序故障、进程挂起、恶意键盘或
辅助功能服务，以及操作系统被攻破或 root 权限滥用，仍是重要限制。
自动填充、同步、混合 KEM 和 SLH-DSA 尚未实现。生物识别信息的启用和失效，
以及优化后 APK 的运行情况，仍需设备验证；源码和构建检查记录在
[生物识别验证报告](docs/BIOMETRIC_VERIFICATION.md)中。

许可证：[MIT](LICENSE)。图标和品牌相关声明另有文档说明。
