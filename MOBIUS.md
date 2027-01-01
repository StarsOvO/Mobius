# Mobius

Mobius 是基于 APatch 11307 的二次开发：

- 删除 APatch 自制 UI 与 Miuix，界面改用 APatch 11282 的 Material3 UI；
- 内置 **NekoZygisk**（参考 FinaSU / ReZygisk 实现的内置注入引擎），由 `apd` 管理启动；
- 应用显示名为 **Mobius**，applicationId 为 `me.starsovo.mobius`。

## 内置 Zygisk（NekoZygisk）

引擎源码位于 `apd/nekozygisk_engine`（ReZygisk 派生，运行时路径与包名已适配 Mobius），
构建产物经 `scripts/build-nekozygisk.sh` 暂存到 `apd/nekozygisk_assets` 后，以内容寻址方式嵌入 `apd`。

运行路径：

| 用途 | 路径 |
| --- | --- |
| 下次启动开关 | `/data/adb/ap/nekozygisk.json` |
| SUSFS 开关 / 状态 | `/data/adb/ap/susfs_enabled`、`/data/adb/ap/susfs_state.json` |
| 引擎根目录 | `/data/adb/ap/bin/nekozygisk` |
| 当前启动状态 | `/data/adb/ap/nekozygisk/state.json` |
| 启动保护 | `/data/adb/ap/nekozygisk-boot.json` |
| 启动周期 | `/data/adb/ap/startup_epoch.json` |

`apd` 新增命令：

```sh
apd nekozygisk status [--json]
apd nekozygisk enable
apd nekozygisk disable
apd nekozygisk reset-failures
apd nekozygisk recover
apd nekozygisk install-engine
```

控制层语义（参考 FinaSU 的 Zygisk 控制层实现）：

- 开关控制“下次启动是否尝试注入”，不代表当前已生效；
- 外部 Zygisk 提供者（zygisksu、rezygisk 等）活跃时内置引擎自动让位，且不消耗启动尝试；
- 连续三次启动失败后锁存；`recover` 会安装缺失引擎、清除锁存，并把重试安排到下次启动；
- 注入状态为 `injected` / `partial` / `starting` / `failed` / `unverified`；
- 安全模式与已装 Magisk 时跳过；启动完成时只有验证通过的注入才清除失败计数；
- 软重启保留 `/data/adb/ap` 下的状态，替换 zygote 后重新验证注入。

管理器“设置 → NekoZygisk”显示五态（已注入/部分注入/正在启动/注入失败/未验证）、外部提供者、失败次数、下次启动开关与恢复入口。

## 内置 SUSFS 部署层

设置页“内核级隐藏（SUSFS）”提供四层实现：

- 开关只写 `/data/adb/ap/susfs_enabled`（下次启动生效）；
- `apd` 在内核扫描 KPM 目录**之前**，把 `/data/adb/ap/bin/susfs.kpm`
  部署到 `/data/adb/ap/kpm/susfs/susfs.kpm`（0644），关闭时只写 disable 标记；
- boot-completed 用 `SC_KPM_LIST` 回读加载状态写入
  `/data/adb/ap/susfs_state.json`，并一次性注入默认隐藏规则
  （add /data/adb/ap、/data/adb/modules、/data/adb/ap/kpm）；
- 设置页状态行：已加载 / 已部署待重启 / 已让位外部 KPM / 加载失败 / 已关闭。

注意：SUSFS 模块与内核版本一一对应，发行包不带二进制——请把设备内核
对应的 `susfs.kpm` 放入 `/data/adb/ap/bin/`。检测到用户自装的 SUSFS
模块时内置部署自动让位（不覆盖、不禁用）。

## 管理器签名与 KernelPatch 信任

KernelPatch 通过 APK v2 签名证书的 SHA-256 摘要识别管理器。包名改为
`me.starsovo.mobius` 后，随包的 `kpimg` 与 KMI `kernelpatch.ko` 需要包含对应的
信任项，否则管理器无法调用 supercall。

仓库内：

- 签名密钥**不在仓库中**（签名密钥绝不能公开）：本地放在 `keystore/mobius-release.jks`
  （alias `mobius`），CI 从 `SIGNING_KEY` secret 解码；
- `app/src/main/assets/kpimg` 与 `*_kernelpatch.ko`：已把原测试管理器项替换为
  `me.starsovo.mobius` 与上述证书摘要；
- `scripts/build-kpimg.sh`：从 KernelPatch 0.14.0 源码构建带信任项的 kpimg；
- `scripts/patch-kernelpatch-ko.py`：给官方预编译 ko 打补丁。

发布 APK 必须使用与信任项相同的证书，并以 **单独 v2 签名** 签名：

```sh
export KEYSTORE_FILE=$PWD/keystore/mobius-release.jks
export KEY_STORE_PASSWORD=<本地/CI 密钥口令>
export KEY_ALIAS=mobius
export KEY_PASSWORD=<本地/CI 密钥口令>
bash .github/scripts/sign_v2_only.sh app/build/outputs/apk/release
```

正式发布前请替换这份开发密钥，并同步更新 `kpimg`/ko 的信任项；如果改用 CI
secrets 中的其他证书，也必须用该证书重新生成这些内核资产，否则 Mobius 无法被
KernelPatch 认定为管理器。

## 构建

```sh
./scripts/build-nekozygisk.sh      # 生成并嵌入 NekoZygisk
./scripts/build-kpimg.sh           # 可选：从源码重建 kpimg
# 交叉编译 apd 后放到 app/libs/arm64-v8a/libapd.so
./gradlew :app:assembleRelease
```

`app/build.gradle.kts` 中有 `buildZygisk` 与 `cargoBuild` 的依赖关系；在无法运行
NDK x86_64 宿主机工具的设备上，可设置 `MOBIUS_NDK_CC` 指向
`scripts/android-clang-fallback.sh`，让 CMake 使用本机 clang 配合 NDK sysroot。
