# Mobius

**Mobius** is a fork of [APatch](https://github.com/bmax121/APatch) that ships a
clean Material 3 experience with a built-in Zygisk engine, an optional SUSFS
deployment layer and a set of quality-of-life features for daily use.

> The patching of Android kernel and Android system — a kernel-based root
> solution for Android GKI devices, with APM (Magisk-like) modules, KPM
> (kernel patch modules) and a built-in Zygisk implementation.

---

## Highlights

- **Material 3 UI** — the manager uses the classic APatch 11282 Material
  design; the 11307 custom UI and Miuix are removed.
- **NekoZygisk** — a built-in Zygisk engine derived from ReZygisk/FinaSU,
  fully controlled by `apd`:
  - a next-boot switch with the real injection state shown separately
    (injected / partial / starting / failed / unverified),
  - automatic step-aside when an external provider (Zygisk Next, ReZygisk,
    …) is installed — without burning failure attempts,
  - a three-strikes failure latch with a one-tap recovery.
- **SUSFS layer** — deploy a kernel-matched `susfs.kpm` from
  `/data/adb/ap/bin/` automatically before the kernel KPM scan, with status
  read-back, default hide rules and step-aside for user-installed modules.
- **Module sources** — the official catalogue plus a built-in
  [ShizuSU-Modules](https://qianyumeng0228.github.io/ShizuSU-Modules/) list;
  add your own sources by URL or import a local `modules.json`. Modules are
  labelled KPM / Meta / Zygisk / APM.
- **Backup & restore** — one-tap `Mobius-bat-<time>.mbt` archives of the
  superuser list plus every installed module and its configuration.
- **Batch su exclude** — deny (or un-deny) every app at once; already
  granted apps are never touched.
- **GitHub download acceleration** — direct connection first, mirror
  prefixes as fallback (gh-proxy, hk.gh-proxy, moeyy, homeboyc, akams,
  ghfast, ghproxy.net, gh.llkk.cc), with a built-in speed test and
  user-defined prefixes.
- 42-language UI, Material 3 expressive theming, boot-image patching with a
  guard that refuses to run without a parsed boot image.

## Installation

1. Build (or download) the manager APK and patch your boot image with it —
   the shipped `kpimg` / `kernelpatch.ko` assets trust **only** the Mobius
   signing certificate, so a stock APatch kernel will not recognize this
   manager.
2. Flash the patched boot image, install the manager and grant root.
3. Package id: `me.starsovo.mobius`.

> A patched kernel trusts exactly one manager certificate. If you re-sign the
> APK with a different key, rebuild the kernel assets
> (`scripts/build-kpimg.sh`, `scripts/patch-kernelpatch-ko.py`) first.

## Building

Requirements: JDK 21, Android SDK + NDK, Rust (stable, `aarch64-linux-android`
target), `aarch64-linux-gnu-gcc` for the kpimg payload.

```sh
# optional: rebuild the built-in Zygisk engine assets
bash scripts/build-nekozygisk.sh

# optional: rebuild kpimg from KernelPatch source with your trust entry
MANAGER_PACKAGE_NAME=me.starsovo.mobius \
KEY_STORE_PASSWORD=... KEY_PASSWORD=... \
bash scripts/build-kpimg.sh

# the manager
./gradlew :app:assembleRelease
```

Signing is v2-only (`.github/scripts/sign_v2_only.sh`); CI reads the keystore
from the `SIGNING_KEY` secret. The version code is `epoch + commit count`
(`version.properties`, epoch `30000`) — the CI asserts both the formula and
the produced APK.

## Repository layout

- `apd/` — the root daemon (Rust) plus `nekozygisk_engine/` (the bundled
  Zygisk engine) and the SUSFS deployment logic.
- `app/` — the Material 3 manager.
- `app/src/main/assets/` — `kpimg` and per-KMI `kernelpatch.ko` with the
  Mobius trust entry.
- `.github/workflows/build.yml` — release CI.

## Credits

- [APatch](https://github.com/bmax121/APatch) & [KernelPatch](https://github.com/bmax121/KernelPatch) by bmax121 — base project.
- [KernelSU](https://github.com/tiann/KernelSU) — module and UI origins.
- [FinaSU](https://github.com/WeIsLoli/FinaSU) — Zygisk control-layer reference and mirror list.
- [ReZygisk](https://github.com/PerterPon/ReZygisk) / [Zygisk Next](https://github.com/LSPosed/LSPosed) — injection engine lineage.
- [SUSFS](https://gitlab.com/susfs4android) — kernel-level hiding.
- [ShizuSU-Modules](https://qianyumeng0228.github.io/ShizuSU-Modules/) — built-in module catalogue.

## License

The manager is licensed under [GPL-3.0](./LICENSE). The bundled NekoZygisk
engine keeps its upstream notices (`apd/nekozygisk_engine/`, AGPL-3.0 lineage
documented in `UPSTREAM.md`).

---

## 简体中文

**Mobius** 是 [APatch](https://github.com/bmax121/APatch) 的分支：管理器改用
APatch 11282 的 Material 3 界面（移除自制 UI 与 Miuix），内置 **NekoZygisk**
注入引擎（参考 FinaSU / ReZygisk），支持 SUSFS 部署层、模块仓库多源、
备份导出导入、GitHub 镜像加速等特性。

- 内置 Zygisk：开关只表示“下次启动”，界面同时显示本次启动的真实状态
  （已注入 / 部分注入 / 正在启动 / 注入失败 / 未验证）；检测到 Zygisk Next
  等外部提供者时自动让位；连续三次失败自动锁存并提供一键恢复。
- SUSFS：把与内核匹配的 `susfs.kpm` 放进 `/data/adb/ap/bin/`，apd 会在内核
  扫描前自动部署，启动完成后回读状态并注入默认隐藏规则。
- 备份：一键导出/导入 `Mobius-bat-<时间>.mbt`（授权列表 + 全部模块及配置）。
- 包名 `me.starsovo.mobius`，versionCode = 30000 + 提交数。

安装与构建要点：随包的 `kpimg` / `kernelpatch.ko` 只信任 Mobius 的签名证书，
换签名密钥必须先重建内核资产；构建与签名细节见
[MOBIUS.md](./MOBIUS.md)。请在 Releases 页面下载 APK。
