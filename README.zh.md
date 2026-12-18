# PQVault

[English](README.md) · [Українська](README.uk.md) · [Español](README.es.md) · [中文](README.zh.md)

离线 Android 密码保险库原型：Kotlin/Jetpack Compose 界面和通过 JNI 连接的
Rust 密码学核心。界面为乌克兰语。

**未经独立审计，仅限合成测试数据。完成独立安全审计前，请勿保存真实密码。**

## 当前版本

Android **0.7.0-pqc-prototype**，`versionCode=12`，Android 26+，编译/目标 SDK 35。
通用及 arm64-v8a、armeabi-v7a、x86、x86_64 APK 使用 R8 和资源缩减。
主保险库的创建、打开和保存必须使用本地 PQC v2。

支持 SAF `.pqv`、显式打开应用私有文件、搜索、条目/分组 CRUD、离线图标、主题、
临时显示密码、敏感剪贴板、原生密码生成及经验证的加密保存和恢复暂存。
后台自动锁定默认30秒，可设0–300秒；手动锁定立即生效。没有账户、强制云服务
或 INTERNET 权限；用户选择的 SAF 提供程序可以是远程服务。
此版本不提供主保险库的生物识别解锁。

## 必须使用的本地 PQC 保护

每次 `.pqv` v2 保存使用 **ML-KEM-768 + AES-256-GCM** 和 **ML-DSA-65** 签名密钥
封套。AES 加密全部模型数据，ML-KEM 保护新的随机 DEK。每次保存刷新 DEK、nonce
和 generation ID。认证上下文将封套与文件头和密文绑定。未知版本/suite、篡改、
错误或缺失密钥，以及旧开发格式 v1 都会被拒绝。没有 v1 读取、迁移、仅密码绕过
或密码学 fallback。

私钥位于 `.pqv` 之外：`noBackupFilesDir/pqc/` 中独立的 **320字节** 加密密钥包。
主密码通过 Argon2id → KEK → 随机 DEK → AES-256-GCM 保护密钥包；默认64MiB/3/1。
创建要求重新输入密码确认，并验证原子持久化后的密钥包。Kotlin 只接收密文、公开
指纹和不透明句柄；Rust 拥有种子/私钥。不可信文件中的指纹只是查找提示，不构成
身份信任。

打开的会话保留明文模型和所有者密钥，没有长期主密码副本。锁定使待处理操作失效
并关闭密钥/保险库句柄。后台宽限期内秘密仍在内存中。Rust/JVM/IME/操作系统和临时
副本的清除只能尽力而为。

## 副本与密钥丢失

完成 **Зберегти**（保存）后，用文件管理器复制 `.pqv`。副本保留完整 v2 封套，
需要**相同的对应本地私钥**和密钥包主密码才能打开。不含私有种子、仅密码 DEK
绕过或中间 v1 层。恢复暂存同样是 v2 密文，不含密钥。没有单独的普通备份导出
按钮；未保存的编辑输入不包含在文件中。

**丢失本地密钥包/手机或清除应用数据可能使所有副本无法打开。只有 `.pqv` 和主密码
无法恢复私钥。** 此版本没有密钥导出/导入、密钥丢失恢复、escrow 或迁移流程。
把文件移到另一设备并不会自动移入对应密钥。

保存失败保留加密的 pending/previous recovery。恢复导出使用独立空目标并验证回读，
保留原始 pending 副本。候选文件通过密钥包/密钥、签名、AEAD 和模型检查后才成为
活动文件。SAF 不保证原子写入/cancel/CAS；已开始的写入可能在锁定后完成密文写入。

## 安全范围

仅被盗的 `.pqv` 需要文件中不存在的私有 ML-KEM 密钥。如果密钥包也被盗，弱主密码
仍可被离线猜测。带独立 keyfile 的 KDBX 有类似额外因素；不声称全面优于它。
静态 KEM 不提供前向保密；真实旧副本可被重放，generation ID 不防止回滚。
操作系统/root 和已打开的内存仍在保护范围外。库和协议组合未经审计；最终 NIST
向量测试并不等于 FIPS 模块验证。

Rust/JNI 传输仍是库 API，没有身份管理、撤销或共享界面。混合 KEM、SLH-DSA、
Autofill 和同步未实现。[旧个人归档提案](docs/PERSONAL_PQC_BACKUP_SPEC.md)仅作历史
记录：复用了密钥包布局，没有实现其恢复流程。

## 构建与验证

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

[开发说明](docs/DEVELOPMENT.md)：Arch Linux ARM/Oma Launcher/proot，无需 systemd、
Docker/binfmt；使用原生 ARM Clang、官方 NDK sysroot 和隔离 QEMU，不替换 ARM 系统库。
优化后的 host JNI 仅用于 JVM 测试；源码、密码学参数和生产 API 相同。
发布路径：`android/app/build/outputs/apk/release/app-universal-release.apk` 以及
`app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk`；调试版：
`android/app/build/outputs/apk/debug/app-universal-debug.apk`。

[实际命令、数量、哈希和限制](docs/PQC_V2_VERIFICATION.md)。
**仪器化测试仅完成编译；它和优化 APK 均未在设备上执行。** 没有自动安装。
真实数据前仍需设备验收和对 framing/JNI/存储/密码学组合的独立审查。

固定版本：Rust 1.94.0、Gradle 8.11.1、AGP 8.9.2、Kotlin 2.1.20、SDK 35/NDK r27d；
argon2 0.5.3、aes-gcm 0.10.3、ml-kem 0.3.4、ml-dsa 0.1.2、hkdf 0.12.4、sha2 0.10.9、
zeroize 1.8.2、keepass 0.18.5。Lockfiles/checksums 纳入版本控制；不声称 APK 逐位可重现。
使用开发签名而非生产密钥；不同证书无法原位升级。卸载会丢失私钥/recovery。

[密码学](docs/CRYPTO_SPEC.md) · [v2布局](docs/LOCAL_PQC_V2_SPEC.md) ·
[威胁模型](docs/THREAT_MODEL.md) · [文件/恢复](docs/FILE_STORAGE.md) ·
[自动锁定](docs/AUTO_LOCK.md) · [密码工具](docs/PASSWORD_TOOLS.md) ·
[PQC依赖/向量](docs/PQC_DEPENDENCIES.md) · [KDBX](docs/KDBX_COMPATIBILITY.md)。
历史发布报告另行保留。[GitHub Releases](https://github.com/HolyDieVer/PQVault/releases)。
许可证 [MIT](LICENSE)，图标/品牌声明另有文档。
