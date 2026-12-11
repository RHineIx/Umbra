# Umbra

A lightweight Xposed module for tweaking Android apps. Uses DexKit to keep hooks dynamic across app updates.

## Features

- **Custom hooks** — Create, import and export configurations for apps in scope. The runtime installs exact method rules and DexKit text rules with typed actions. Catalogs are optional and use a URL you supply. Restart a target app after changing its rules.
- **Gboard** — Custom clipboard limits, retention and spacebar icons.
- **Google Play** — Account switching for in-app purchases.
- **Pydroid 3** — App tweaks.
- **Grafika** — UI cleanup and tweaks.
- **Showly** — App tweaks.

## Requirements

- Android 8.0+
- ARM64 (arm64-v8a)
- Xposed framework with API 102 support.

## Installation

1. Grab the latest APK from [Releases](https://github.com/RHineIx/Umbra/releases).
2. Enable Umbra and select the required app scopes.
3. Restart the target apps.

For custom hook diagnostics, enable **LSP Logs** in Umbra, restart the target app and filter the LSPosed module log by `Umbra-CustomHooks`. Matching, skipped rules, installation and first use are recorded separately. The library shows whether a configuration is synced to LSPosed; actual installation is reported in the log after the target starts.

Read the [Custom hooks web guide](docs/index.html) for setup, lookup modes, actions, JSON examples, limits, and troubleshooting. The page is self-contained and can be served with GitHub Pages from the `docs/` directory.

Built with Kotlin, Compose, libxposed and DexKit.
