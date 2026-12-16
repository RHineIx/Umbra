# Umbra

A lightweight Xposed module for tweaking Android apps. Uses DexKit to keep hooks dynamic across app updates.

## Features

- **Custom hooks** — Create, import and export configurations for apps in scope. Lookup modes: exact class & name (including inherited methods), DexKit text, class-scoped text, full signature, and AUTO (exact → class text → text → signature), with typed actions validated at install time, constructor targets, conditional rules, trace mode, an in-APK method browser, and a per-target method cache. Catalogs are optional and use a URL you supply. Restart a target app after changing its rules; updating Umbra itself hot-reloads into running targets where the framework supports it.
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

## Catalog configurations

Ready-made configurations are published in the [official catalog](https://rhineix.github.io/Umbra/sources/catalog.json). To add yours, either fill in the [submission form](https://github.com/RHineIx/Umbra/issues/new?template=add-config.yml) or open a pull request — see [CONTRIBUTING.md](CONTRIBUTING.md). Every submission is reviewed before it is published.
