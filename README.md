<div align="center">

# LSPatch

**An LSPatch-based project with in-place APK execution, build-time MicroG integration, and native storage redirection.**

[![License](https://img.shields.io/badge/License-GPL%20v3-green.svg)](LICENSE)

</div>

---

## Overview

LSPatch allows Android applications to load [Xposed](https://github.com/ElderDrivers/EdXposed) modules without root access. It works by rewriting an APK's manifest so that Android instantiates LSPatch's own `AppComponentFactory` at startup; that factory boots the Xposed framework, loads modules, and then hands control to the original application.

This project is built on [JingMatrix's LSPatch](https://github.com/JingMatrix/LSPatch) and extends it with a redesigned patch pipeline, build-time MicroG bytecode rewriting (ported from [Morphe](https://github.com/hoo-dles/morphe-patches)), a native PLT-hooking storage redirection engine, and several additional runtime features.

---

## Table of Contents

- [How It Differs from Upstream LSPatch](#how-it-differs-from-upstream-lspatch)
- [Architecture](#architecture)
  - [In-Place Execution (Zero-Bloat Mode)](#in-place-execution-zero-bloat-mode)
  - [Legacy Embedded Mode](#legacy-embedded-mode)
  - [Runtime Bootstrap Sequence](#runtime-bootstrap-sequence)
- [Feature Reference](#feature-reference)
  - [Build-Time MicroG Integration](#build-time-microg-integration)
  - [GMS Replacement Redirect](#gms-replacement-redirect)
  - [Storage Redirection](#storage-redirection)
  - [Signature Bypass](#signature-bypass)
  - [SSL/TLS Unpinning](#ssltls-unpinning)
  - [Crash Debugger](#crash-debugger)
  - [Embedded Backup Restore](#embedded-backup-restore)
  - [DocumentsProvider Injection](#documentsprovider-injection)
  - [Dummy Accessibility Service](#dummy-accessibility-service)
  - [ABI Stripping](#abi-stripping)
  - [App Cloning](#app-cloning)
  - [Custom App Icon](#custom-app-icon)
  - [Manager Application](#manager-application)
- [Requirements](#requirements)
- [Installation](#installation)
- [CLI Usage](#cli-usage)
- [Building from Source](#building-from-source)
- [Project Structure](#project-structure)
- [Known Limitations](#known-limitations)
- [Credits & License](#credits--license)
- [Disclaimer](#disclaimer)

---

## How It Differs from Upstream LSPatch

| Area | Upstream LSPatch (JingMatrix) | This Project |
|---|---|---|
| **APK Execution** | Embeds original APK inside `assets/lspatch/origin.apk`; extracts to cache at runtime | Merges all entries directly into patched APK root (zero-bloat); falls back to embedded mode for compatibility |
| **MicroG Support** | None | Build-time DEX bytecode rewriting via `dexlib2` (ported from Morphe) |
| **GMS Redirect** | None | Runtime intent/authority/C2DM rewriting to any installed replacement |
| **Storage** | None | Dual-layer redirection: Java hooks + native PLT hooking with `liblspatch_storage.so` |
| **SSL Unpinning** | None | Hooks Conscrypt, OkHttp v2/v3, and WebViewClient |
| **Crash Debugger** | None | Notification-based crash capture with log persistence |
| **Embedded Backup** | None | Embeds a backup zip into the APK for automatic first-launch restore |
| **DocumentsProvider** | None | Injects a SAF provider exposing the app's private data to file managers |
| **Accessibility Service** | None | Injects a dummy service to prevent background killing |
| **ABI Stripping** | None | Strips unneeded ABIs at patch time |
| **App Cloning** | None | Repackages under a new package name |
| **Custom Icon** | None | Replaces launcher icon at patch time |
| **Patch Pipeline** | Monolithic CLI method | Separated into `PatchSpec` → `ApkPatcher` with typed `ManifestOverrides` and `Logger.stage` progress |
| **CLI Options** | Basic flags | Extended with `--microg`, `--storage-redirect`, `--ssl-unpin`, `--crash-debugger`, `--keep-abi`, `--clone`, `--icon`, `--embed-backup`, and more |

---

## Architecture

### In-Place Execution (Zero-Bloat Mode)

When the patcher does not find an `assets/lspatch/origin.apk` entry to embed (the default for this fork's direct-injection mode with `--injectdex`), all original DEX files, native libraries, and resources remain at their original paths inside the patched APK. Only the loader's companion DEX and the LSPatch native libraries (carried under `assets/lspatch/so/<abi>/`) are added alongside them.

At runtime, `LSPApplication.onLoad()` checks for the nested entry:

```java
var entry = sourceFile.getEntry(ORIGINAL_APK_ASSET_PATH);
if (entry != null) {
    // Legacy embedded mode: extract to cache
    cacheApkPath = originPath.resolve(entry.getCrc() + ".apk");
} else {
    Log.i(TAG, "Running directly from installed apk (zero-bloat mode)");
}
```

In zero-bloat mode, `appInfo.sourceDir` points directly at `/data/app/.../base.apk` — the installed APK itself. No extraction, no cache copy, no doubled storage.

### Legacy Embedded Mode

For backward compatibility, the patcher still supports the upstream approach: the original APK is stored as a nested zip at `assets/lspatch/origin.apk`. Entries that don't need modification are *linked* into the nested copy (via `apkzlib`'s `ZFile.mergeFrom`) rather than duplicated, keeping the patched APK close to the original's size.

At runtime the loader extracts the nested APK to `<dataDir>/cache/lspatch/origin/<crc>.apk` on first launch and uses a CRC-based filename so that a re-installation with an updated patch skips re-extraction if the original hasn't changed.

### Runtime Bootstrap Sequence

```mermaid
sequenceDiagram
    participant Android
    participant MetaLoader as LSPAppComponentFactoryStub
    participant PatchLoader as patch_loader.cpp
    participant LSPApp as LSPApplication.onLoad()
    participant App as Original Application

    Android->>MetaLoader: Instantiate AppComponentFactory
    MetaLoader->>PatchLoader: Load native library (JNI_OnLoad)
    PatchLoader->>PatchLoader: Build framework ClassLoader hierarchy
    PatchLoader->>LSPApp: Call onLoad()
    LSPApp->>LSPApp: Parse config.json from assets
    LSPApp->>LSPApp: Restore embedded backup (if present)
    LSPApp->>LSPApp: Install crash debugger (if enabled)
    LSPApp->>LSPApp: Connect to Manager or init LocalService
    LSPApp->>LSPApp: Resolve feature config (Manager → cache → embedded)
    LSPApp->>LSPApp: Disable ART profile saving
    LSPApp->>LSPApp: Init Xposed framework (Startup.initXposed / bootstrapXposed)
    LSPApp->>LSPApp: Track target LoadedApk
    LSPApp->>LSPApp: Load Xposed modules
    LSPApp->>LSPApp: Install signature bypass hooks
    LSPApp->>LSPApp: Realize target ClassLoader (fires onPackageLoaded)
    LSPApp->>LSPApp: Switch ClassLoaders (stub ↔ app)
    LSPApp->>LSPApp: Activate GMS redirect, Storage Redirection, MicroG, SSL Unpinning
    LSPApp->>App: Hand control to original Application
```

> [!NOTE]
> The class loader is intentionally **not** built during `createLoadedApkWithContext()`. Building it triggers the app's `AppComponentFactory` `<clinit>`, which a packed app can use as a native anti-tamper gate. The class loader is only realized after all hooks, modules, and signature bypass are armed.

---

## Feature Reference

### Build-Time MicroG Integration

**Origin:** Ported from [hoo-dles/morphe-patches](https://github.com/hoo-dles/morphe-patches) and adapted from Java/Kotlin into the LSPatch build pipeline.

**How it works:** The patcher runs a streaming DEX pass over every `classesN.dex` using `dexlib2`. For each class and method:

1. **String Rewriting** — `const-string` instructions referencing Google Play Services packages, permissions, intent actions, content provider authorities, and capabilities are rewritten from `com.google.*` to `<vendor>.*` (default: `app.revanced`). The full list of ~150 targets is defined in `MicroGConstants.java`. Content URIs (`content://<authority>/...`) and the `subscribedfeeds` provider are handled as special cases.

2. **Method Fingerprinting** — Methods matching the signatures of `isGooglePlayServicesAvailable`, `GooglePlayUtility`, and `ServiceCheck` are identified by name, parameters, return type, access flags, and string literals in their body. Matched methods are replaced with stubs that return `0` (SUCCESS) or `return-void`.

3. **Credential Manager Adjustment** — Calls to `CredentialOption$Builder.setIsSystemProviderRequired` are preceded by `const/4 vD, 0` to force the boolean argument to `false`.

4. **Idempotency** — Strings already prefixed with the vendor name are skipped, preventing corruption on re-patch.

**CLI:** `--microg` enables integration; `--microg-vendor <prefix>` sets the vendor (default: `app.revanced`).

**At runtime**, `MicroGSupport.init()` hooks `Activity.onStart` to verify on first launch that the MicroG GmsCore package is installed and prompt the user to whitelist it from battery optimizations. `MicroGLogger` provides diagnostic logging.

### GMS Replacement Redirect

**Origin:** Newly implemented for this project.

A standalone runtime system that redirects the app's Google Play Services traffic to any installed replacement package (e.g., MicroG, ReVanced GmsCore). Unlike the MicroG integration which rewrites DEX at build time, this operates at runtime by hooking:

- `Intent.setPackage`, `setComponent`, `setClass`, `setClassName`, `readFromParcel` — package redirect
- `Intent.setAction`, `getAction` — C2DM action namespace rewriting
- `ContentResolver.acquireProvider`, `acquireContentProviderClient`, `call` — authority redirect
- `startActivity`, `startActivityForResult` — CHOOSE_ACCOUNT routing to system picker
- `GoogleApiAvailability.isGooglePlayServicesAvailable` (and Light/Util variants) — forced SUCCESS

Authority rewriting is conditional: only replacements that renamed their namespaces (detected via `Constants.renamesGoogleNamespaces()`) have their authorities rewritten; a build using Google's own names is left alone.

**CLI:** `--gms-replacement <vendor.android.gms>`

### Storage Redirection

**Origin:** Ported from Storage Redirection Patcher concepts, with a new native PLT-hooking layer developed specifically for this project.

Redirects the app's filesystem access to an isolated container directory (default: `/storage/emulated/0/Containers/{pkg}`).

#### Java Layer (`StorageRedirector.java`)

Hooks via Xposed:
- `Context.getDataDir`, `getFilesDir`, `getCacheDir`, `getDatabasePath`, `getSharedPreferences`, `getExternalFilesDir`, etc.
- `Environment.getExternalStorageDirectory`, `getExternalStoragePublicDirectory`
- `File(String)`, `File(String, String)`, `File(File, String)` constructors
- `FileInputStream`, `FileOutputStream`, `RandomAccessFile` constructors
- `SQLiteDatabase.openDatabase`, `openOrCreateDatabase`
- `ClassLoader` path methods (DexClassLoader, PathClassLoader, BaseDexClassLoader)

Each path is translated through `toContainerPath()`, which applies custom rules (longest-prefix match) first, then falls back to general container mapping:
- `/data/user/0/<pkg>/*` → `<container>/data/data/<pkg>/*`
- `/storage/emulated/0/*` → `<container>/*`

**Exemptions** prevent redirection of native libraries (`.so`, ELF binaries), code caches, WebView data, Xposed/LSPatch internals, GMS/MicroG databases, and standard binary formats (`.dex`, `.jar`, `.apk`).

#### Native Layer (`liblspatch_storage.so`)

A C++ shared library installed via PLT hooking (using [LSPlant](https://github.com/LSPosed/LSPlant)'s `lsplt` framework) that intercepts libc filesystem calls **before** they reach the kernel:

**Hooked functions:** `open`, `open64`, `openat`, `openat64`, `fopen`, `stat`, `stat64`, `lstat`, `lstat64`, `fstatat`, `fstatat64`, `fstat`, `fstat64`, `access`, `faccessat`, `mkdir`, `mkdirat`, `rename`, `renameat`, `unlink`, `unlinkat`, `rmdir`, `remove`, `opendir`, `readdir`, `readdir64`, `closedir`, `close`, `dup`, `dup2`, `dup3`, `chmod`, `fchmod`, `fchmodat`, `readlink`, `readlinkat`, `realpath`, `statfs`, `statfs64`, `statvfs`, `statvfs64`, `fstatfs`, `fstatfs64`, `fstatvfs`, `fstatvfs64`

**Key features:**
- **Path Translation Engine** (`PathTranslator`) — normalizes paths, resolves aliases (`/sdcard`, `/storage/self/primary`, `/mnt/sdcard`), applies custom rules with longest-prefix matching, and maps internal/external storage to the container
- **File Descriptor Tracking** — tracks `open`/`openat` FDs to resolve relative `*at()` calls via `dirfd`
- **Thread-Local Recursion Guard** — prevents infinite re-entry when hooks call hooked functions
- **Native Library Exemption** — dynamically discovers and registers `.so` directories to prevent redirection of native code loading
- **Parent Directory Auto-Creation** — `EnsureParentDirs()` creates intermediate directories for write operations targeting container paths
- **Custom Rule Support** — per-package, read-only flagged rules with `{pkg}` and `{container}` template expansion; aliases are auto-synthesized for all storage mount points

**CLI flags:** `--storage-redirect`, `--container-path <template>`, `--sr-internal`, `--sr-external`, `--sr-databases`, `--sr-preferences`, `--sr-constructors`, `--sr-logging`, `--storage-spoof`, `--custom-rule <virtual>=<real>`

#### Android 14 BAL Compliance

On Android 14+, background activity launch restrictions prevent an app from prompting for `MANAGE_EXTERNAL_STORAGE` during container initialization. The redirector hooks `Activity.onStart` and `Application.onCreate` lifecycle callbacks to trigger the permission request through a foreground Activity context on first launch.

### Signature Bypass

**Origin:** Inherited from upstream LSPatch, with extensions.

Four levels of signature bypass, controlled by `--sigbypasslv <0-3>`:

| Level | Mechanism |
|---|---|
| **0** | Disabled |
| **1** (PM) | Hooks `PackageParser.generatePackageInfo`, `PackageInfo.CREATOR`, `ApplicationPackageManager.getPackageInfo`, `getPackageArchiveInfo`, and `hasSigningCertificate` to report the original certificate |
| **2** (PM+openat) | Adds native `openat` hooking to redirect reads of the installed APK to the stored original, so code that parses the APK file directly sees the original signature |
| **3** (PM+openat+svc) | Adds raw `svc` (syscall) instruction patching for packers that bypass libc with inline syscalls |

The original certificate is stored as Base64-encoded metadata (`lspatch`) in the patched APK's manifest and cached per-package at runtime. Level 3 is documented as potentially detectable by apps that verify their own code integrity.

### SSL/TLS Unpinning

**Origin:** Newly implemented for this project.

Hooks the following to bypass certificate pinning:

- **Conscrypt `TrustManagerImpl`** — `checkTrusted`, `checkTrustedRecursive`, `checkServerTrusted`
- **OkHttp v3/v4** — `CertificatePinner.check`
- **OkHttp v2** — `com.squareup.okhttp.CertificatePinner.check`
- **WebViewClient** — `onReceivedSslError` (auto-proceeds)

**CLI:** `--ssl-unpin`

### Crash Debugger

**Origin:** Newly implemented for this project.

Installs a global `UncaughtExceptionHandler` that:
1. Formats a detailed crash report (package, PID/UID, thread, device info, full stack trace)
2. Persists the log to `/storage/emulated/0/.lspatch_logs/crash_<pkg>_<timestamp>.log` (falls back to cache dir)
3. Posts a high-priority Android notification with the crash details

**CLI:** `--crash-debugger`

### Embedded Backup Restore

**Origin:** Newly implemented for this project.

A backup ZIP can be embedded into the patched APK at `assets/lspatch/backup.zip`. On first launch, `BackupRestorer` unpacks it to the app's data directory (or storage container if redirection is enabled). Files under `internal/` are restored to internal storage; files under `external/` to external storage. Cache, code_cache, and OAT directories are skipped. A CRC-based marker file prevents re-extraction on subsequent launches.

**CLI:** `--embed-backup <path.zip>`

### DocumentsProvider Injection

**Origin:** Newly implemented for this project.

Injects a `DocumentsProvider` into the patched APK's manifest that exposes the app's private data directory through Android's Storage Access Framework. This allows external file managers to browse the app's data without root.

The provider class (`LSPatchDocumentsProvider`) lives in the loader DEX. Because the app's own class loader cannot resolve it, a filtering bridge `ClassLoader` is spliced into the parent chain, and `AppComponentFactory.instantiateProvider` is hooked to return the correct instance.

**CLI:** `--documents-provider`

### Dummy Accessibility Service

**Origin:** Newly implemented for this project.

Injects a no-op accessibility service declaration into the manifest. When enabled by the user in system settings, Android treats the app as an accessibility service and prevents it from being killed in the background.

**CLI:** `--accessibility-dummy`

### ABI Stripping

**Origin:** Newly implemented for this project.

Strips native libraries for architectures the target device does not need, reducing APK size.

**CLI:** `--keep-abi arm64-v8a` (comma-separated list of ABIs to keep)

### App Cloning

**Origin:** Newly implemented for this project.

Repackages the APK under a new package name, allowing multiple copies of the same app to be installed side-by-side.

**CLI:** `--pkg <new.package.name>`

### Custom App Icon

**Origin:** Newly implemented for this project.

Replaces the app's launcher icons (all densities and XML adaptive icon references) with a provided image file at patch time. XML vector drawables referenced by the icon are detected via `resources.arsc` parsing, and their `.xml` extension is rewritten to `.png` in the resource table so the rasterized replacement is used.

**CLI:** `--app-icon <image.png>`

### Manager Application

The Manager is a Material 3 (Jetpack Compose) Android application that provides a GUI for all patching operations. Key manager-specific features include:

- **Patch Management** — select apps, configure all options via UI controls, monitor patch progress with per-step status
- **Module Management** — add, remove, enable/disable Xposed modules per patched app; scope bindings
- **Local & Cloud Backup** — full app data backup/restore with per-app folder scope selection, overwrite mode, auto-backup scheduling via `JobScheduler`, and Google Drive cloud backup (OAuth 2.0 PKCE + Drive API v3)
- **Storage Dashboard** — visual overview of container storage usage per patched app
- **Hot Reload** — push module updates to running patched apps without reinstalling
- **Dynamic Feature Config** — per-app feature configuration served to patched apps at runtime via `ContentProvider`
- **Repo Browser** — browse and install modules from online Xposed module repositories
- **Logs** — view LSPatch and Xposed framework logs
- **Shizuku Integration** — optional Shizuku/ADB-based installation for seamless APK updates

---

## Requirements

- Android 9.0 (API 28) or higher
- Target device architectures: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`
- For MicroG integration: a compatible MicroG GmsCore package installed on the device
- For cloud backup: a Google Cloud project with Drive API enabled and OAuth 2.0 credentials

---

## Installation

Download the pre-built Manager APK from the Releases page and install it. The Manager handles patching, module management, and backup operations through its UI.

For command-line usage, download the standalone CLI JAR.

---

## CLI Usage

```bash
java -jar lspatch.jar <apk> [options]
```

**Core Options:**

| Flag | Description |
|---|---|
| `-o, --output <dir>` | Output directory (default: `.`) |
| `-f, --force` | Overwrite existing output |
| `-d, --debuggable` | Set app debuggable |
| `-l, --sigbypasslv <0-3>` | Signature bypass level |
| `-k, --keystore <path> <pass> <alias> <aliaspass>` | Custom signing keystore |
| `--manager` | Use installed Manager for module loading |
| `--manager-package <pkg>` | Custom manager package name |
| `-m, --embed <module.apk>` | Embed module APK(s) |
| `--injectdex` | Inject loader DEX directly (zero-bloat) |
| `-v, --verbose` | Verbose output |

**Manifest Overrides:**

| Flag | Description |
|---|---|
| `--version-code <N>` | Override versionCode |
| `--name <label>` | Override app name |
| `--target-sdk <N>` | Override targetSdkVersion |
| `--extract-libs` | Force extractNativeLibs=true |
| `--cleartext` | Force usesCleartextTraffic=true |
| `--add-permission <perm>` | Add uses-permission (repeatable) |
| `--pkg <name>` | Clone with new package name |
| `--app-icon <image>` | Custom launcher icon |

**Feature Flags:**

| Flag | Description |
|---|---|
| `--microg` | Enable MicroG integration |
| `--microg-vendor <prefix>` | MicroG vendor prefix (default: `app.revanced`) |
| `--gms-replacement <pkg>` | Redirect GMS traffic to replacement |
| `--fake-signature` | Declare fake-signature for ROM spoofing |
| `--storage-redirect` | Enable storage redirection |
| `--container-path <tpl>` | Container path template (default: `Containers/{pkg}`) |
| `--sr-internal <bool>` | Redirect internal data |
| `--sr-external <bool>` | Redirect external storage |
| `--sr-databases <bool>` | Redirect SQLite databases |
| `--sr-preferences <bool>` | Redirect SharedPreferences |
| `--sr-constructors <bool>` | Redirect File/stream constructors |
| `--sr-logging` | Log redirection operations |
| `--storage-spoof <bool>` | Enable native PLT spoofing |
| `--custom-rule <virt>=<real>` | Custom path mapping (repeatable) |
| `--ssl-unpin` | Enable SSL/TLS unpinning |
| `--crash-debugger` | Enable crash debugger |
| `--documents-provider` | Inject DocumentsProvider |
| `--accessibility-dummy` | Inject dummy accessibility service |
| `--keep-abi <abi,...>` | ABIs to keep (strip others) |
| `--embed-backup <zip>` | Embed backup for first-launch restore |

---

## Building from Source

**Prerequisites:**
- JDK 17+
- Android SDK with platform 35, build-tools 35.0.0, and NDK r29+
- Gradle 8.x (wrapper included)

```bash
git clone https://github.com/expirt/Lspatch-Zero-bloat.git
cd Lspatch-Zero-bloat

# Build the Manager APK
./gradlew :manager:assembleRelease

# Build the standalone CLI JAR
./gradlew :jar:packageJar
```

The Manager APK is output to `manager/build/outputs/apk/release/manager-release.apk`.
The CLI JAR is output to `jar/build/libs/`.

---

## Project Structure

```
lspatch/
├── patch/              # Build-time APK patching engine
│   └── microg/         # MicroG DEX rewriter (ported from Morphe)
├── patch-loader/       # Runtime loader (injected into patched apps)
│   ├── loader/         # Java: LSPApplication, StorageRedirector, GmsRedirector,
│   │                   #        SigBypass, SSLUnpinning, CrashDebugger, MicroGSupport,
│   │                   #        BackupRestorer, DummyAccessibilityService
│   ├── service/        # IPC services for module delivery
│   └── jni/            # Native: PLT hooks, path translation, descriptor tracking
├── meta-loader/        # Stub AppComponentFactory and companion components
├── manager/            # Android Manager app (Jetpack Compose, Material 3)
│   ├── ui/             # Screens, navigation, components
│   ├── manager/        # BackupManager, AutoBackupScheduler, GoogleDriveManager,
│   │                   #   StorageDashboardManager, ProfileManager
│   ├── config/         # ConfigManager, AppFeaturesStore, KeyStore
│   ├── data/           # Models, repositories, database (Room)
│   └── service/        # ManagerResidentService
├── share/
│   ├── java/           # PatchConfig, FeatureConfig, Constants, LSPConfig
│   └── android/        # Remote services, module loading, preference stores
├── core/               # LSPosed/Xposed framework core
├── apkzlib/            # Fork of Android's apkzlib (ZIP manipulation, signing)
├── jar/                # Standalone CLI JAR packaging
└── docs/               # Documentation
```

---

## Known Limitations

- **Split APKs** — The patcher processes split APKs as a set, but only the base APK carrying the `<application>` element is fully rewritten. Some apps with complex split configurations may require manual handling.

- **Resource Hooking** — Legacy Xposed resource hooking (`XResources`) may be unavailable on some device/ROM combinations due to class-loader resolution constraints. Method hooking is unaffected.

- **Signature Bypass Level 3** — Instruments raw `svc` (syscall) instructions. Apps that verify their own code integrity may detect the instrumented sites.

- **Storage Redirection and Native Code** — Apps that load native libraries from paths the redirector has mapped may encounter issues. The redirector dynamically detects and exempts native library directories, but edge cases exist with custom native loaders.

- **MicroG Compatibility** — The build-time DEX rewriting covers ~150 known Google Play Services string targets. Apps using undocumented or obfuscated GMS APIs may not be fully covered.

---

## Credits & License

This project is licensed under the [GNU General Public License v3.0](LICENSE).

### Core Projects

| Project | Authors | Contribution |
|---|---|---|
| [LSPatch](https://github.com/JingMatrix/LSPatch) | JingMatrix, Windysha, LSPosed Team | Base LSPatch project, patch-loader architecture, Xposed framework integration |
| [LSPosed](https://github.com/LSPosed/LSPosed) | LSPosed Team | Xposed framework implementation for modern Android |
| [LSPlant](https://github.com/LSPosed/LSPlant) | LSPosed Team | ART hooking framework; provides `lsplt` PLT hooking used by the native storage layer |
| [Morphe Patches](https://github.com/hoo-dles/morphe-patches) | hoo-dles, MorpheApp | MicroG GMS bytecode rewriting logic (ported to Java and adapted for LSPatch) |

### Libraries and Tools

- [dexlib2 / smali](https://github.com/google/smali) — DEX parsing and rewriting
- [apkzlib](https://android.googlesource.com/platform/tools/apkzlib/) — APK ZIP manipulation and signing (forked copy in `apkzlib/`)
- [Gson](https://github.com/google/gson) — JSON serialization
- [JCommander](https://jcommander.org/) — CLI argument parsing
- [Jetpack Compose](https://developer.android.com/jetpack/compose) & [Material 3](https://m3.material.io/) — Manager UI
- [Shizuku](https://shizuku.rikka.app/) — Privileged operations without root

---

## Disclaimer

> [!WARNING]
> **This project is provided as-is. No support, bug fixes, or feature requests are guaranteed.**
> If you want to change something, fork it and modify it yourself.
>
> This software is intended for personal use, development, and educational purposes. Users are responsible for ensuring they comply with applicable laws and the terms of service of any applications they modify.
