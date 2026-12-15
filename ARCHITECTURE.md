# TermuxS (`com.android.termuxs`) Android Architecture

## 1. Package & Module Topology
- **Application ID / Namespace**: `com.android.termuxs`
- **Prefix / Home**: `/data/data/com.android.termuxs/files/usr` and `/data/data/com.android.termuxs/files/home`
- **APK Build**: Run `build-apk.ps1` (requires JDK 17 + Android SDK) or trigger `.github/workflows/build-apk.yml` in GitHub Actions to generate `com.android.termuxs.apk`.
```text
shelldeck-android/
├── settings.gradle.kts
├── terminal-emulator/      # Upstream termux-app PTY + VT100/xterm-256color engine
├── terminal-view/          # Upstream termux-app Canvas renderer + Gesture/IME input
├── termux-shared/          # TermuxConstants ($PREFIX, $HOME), UrlUtils, ExtraKeysView
└── app/                    # Modern Kotlin + Jetpack Compose Material 3 Shell & Productivity Suite
    ├── terminal/           # EnhancedTerminalView, CommandBufferTracker, WrappedUrlResolver
    ├── autocomplete/       # CommandAutocompleteEngine (~/.bash_history, ~/.zsh_history, snippets, CWD)
    ├── ui/                 # UrlActionBottomSheet, SmartClipboardBar, Multi-Tab Chrome, Theme Switcher
    ├── bridge/             # HostSnippetBridge, EncryptedVault (Android Keystore + SQLCipher Room)
    └── network/            # SftpAndTunnelService (SSHJ SFTP + -L/-R/-D Foreground Service)
```

## 2. Preserving 100% Termux Bootstrap & POSIX Compatibility
- **Package & UID Path Rule**: Termux bootstrap archives (`libtermux-bootstrap.so`) hardcode `/data/data/com.termux/files/usr` (`$PREFIX`) inside ELF `RPATH` and shebangs (`#!/data/data/com.termux/files/usr/bin/sh`).
  - Keep `applicationId = "com.termux"` (or rebuild bootstrap packages with a custom prefix via `termux-packages/scripts/properties.sh`).
  - Preserve `TermuxInstaller.setupBootstrapIfNeeded()` and `TermuxService` foreground binder so `pkg`/`apt`, `$PREFIX`, `$HOME`, `$TMPDIR`, and executable permissions (`0700`/`0755`) work identically.
- **Engine Defaults (verified from `termux.apk` DEX)**:
  - `DEFAULT_TERMINAL_TRANSCRIPT_ROWS = 2000` (`min = 100`, `max = 50000`)
  - `TERMINAL_CURSOR_BLINK_RATE`: `0` (disabled) or `100..2000 ms`
  - `DEFAULT_IVALUE_EXTRA_KEYS`: 2×7 Termux extra-keys matrix

## 3. Three Mandatory Interactive Terminal Enhancements
1. **Inline Command Autocomplete (`CommandAutocompleteEngine` + `EnhancedTerminalView`)**:
   - Intercepts IME commits, hardware keystrokes, backspace, Enter, and Ctrl+C/U/W to maintain a lightweight shadow input buffer for the current prompt line.
   - Queries `~/.bash_history`, `~/.zsh_history`, Room Snippets DAO, curated Linux/SSH/`pkg` command catalog, and CWD directory entries on `Dispatchers.IO`.
   - Tapping a suggestion calls `session.write(suggestion.remainingSuffix)`.
2. **Interactive Wrapped URL Detection (`EnhancedTerminalView` + `UrlActionBottomSheet`)**:
   - On single tap, maps `(x, y)` to `(row, col)` in `TerminalBuffer`, walks backwards/forwards across `mLineWrap` flags to reconstruct the full logical line, runs `UrlUtils.extractUrls()`, and verifies the tapped column falls inside the URL span.
   - Launches `UrlActionBottomSheet` with **Open in Browser** (`Intent.ACTION_VIEW`), **Copy URL**, and **Share** (`Intent.ACTION_SEND`).
3. **Smart Clipboard Detection & Quick Paste (`SmartClipboardBar`)**:
   - Reads `ClipboardManager` on `ON_RESUME` / terminal focus / input bar tap (Android 10+ compliant).
   - Displays a floating quick-paste chip above the soft keyboard and warns with a safety confirmation dialog whenever `\n` or `\r` is detected.

## 4. Security & Background Services
- **Vault**: Room database encrypted with **SQLCipher** whose 256-bit passphrase is generated and sealed with **Android Keystore (`MasterKey.KeyScheme.AES256_GCM`)** via `EncryptedSharedPreferences`.
- **SFTP & Tunnels**: `SftpAndTunnelService` runs as a dedicated `ForegroundService` (`connectedDevice`/`dataSync`) using **SSHJ** (`net.schmizz:sshj`) so SFTP transfers and `-L` / `-R` / `-D` tunnels persist seamlessly alongside `TermuxService` terminal sessions.
