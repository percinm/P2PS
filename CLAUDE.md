# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

P2PS is a Kotlin Multiplatform + Compose app that sends files between devices on the same LAN (Android, iOS, Windows/macOS/Linux desktop). There is no central server: every device runs both an HTTP server and a client. README, code comments and all user-facing strings are in Turkish; keep new ones consistent.

## Commands

Run from this directory (the Gradle root). JDK 17+.

```shell
./gradlew :composeApp:run                 # Desktop app
./gradlew :androidApp:assembleDebug       # Android APK
./gradlew :composeApp:jvmTest             # all unit tests
./gradlew :composeApp:jvmTest --tests "org.percin.p2ps.transfer.ReceiverSessionTest"                    # one class
./gradlew :composeApp:jvmTest --tests "org.percin.p2ps.transfer.ReceiverSessionTest.metaOfDifferentFileIsIgnored"  # one test
```

iOS: open `iosApp/iosApp.xcodeproj` in Xcode. iOS targets are only declared when Gradle runs on macOS, so on Windows/Linux `iosMain` is **not compiled at all**; changes there are unchecked.

Versions live in `gradle/libs.versions.toml` and the Gradle wrapper properties.

## Modules and source sets

- `composeApp`: shared KMP library with nearly all code, including the UI (`App.kt` for navigation and engine events, `ui/` for theme, components and pages; `ScreensRenderTest` writes screenshots to `composeApp/build/screens`) and the desktop entry point (`jvmMain/.../main.kt`). Under AGP 9 a KMP module cannot be an Android application, hence the separate module below. Its namespace (`org.percin.p2ps.shared`) must differ from the app's.
- `androidApp`: thin Android shell (manifest, icons, `MainActivity`, `P2PSApplication`). `composeApp` cannot depend on it, so `P2PSApplication` registers itself via `AppContext.init`, and shared Android code gets its `Context` from `AppContext.instance`.
- `src/androidJvmMain` is not a real source set: the directory is added as a `srcDir` to both `androidMain` and `jvmMain`. It holds the `java.net` code (UDP socket, network interfaces).
- The Ktor `P2PServer` is a single class in `commonMain`, used by all platforms.

Platform differences go through `expect`/`actual` (UDP socket, pickers, `openFileSource`, `SettingsStore`, device info in `DeviceInfo`, firewall, `BackgroundTransferSupport`); a new `expect` needs android, jvm and ios actuals.

## Architecture

`DiscoveryViewModel` is the composition root: it creates the `PeerApi` client, `P2PServer`, `PeerDiscoveryService` and `FileTransferEngine`, and wires the server's `on…` callbacks to the engine. The server only does HTTP; all transfer logic is in the engine.

**Discovery:** `PeerBeacon` broadcasts a JSON `PeerAnnounce` over UDP 9877, only for limited windows (15 s at startup and on refresh, 3 s when a new peer appears). Peers are listed immediately as offline, then marked online by HTTP `/ping`; a 30 s check marks them offline after two failures. Announces are unauthenticated: an online peer's address only changes if its old address stops answering `/ping` with the same ID. Manual IP entry skips UDP and uses `/ping` directly.

**Transfer** (HTTP 8765, DTOs in `model/Peer.kt`, client in `PeerApi`):
1. The sender derives the file ID from content (name + size + three 64 KB samples) and posts `/transfer/start`.
2. `acceptTransfer` validates metadata, pairing code and path, then emits on `incomingRequests` and waits up to 60 s for the user. It rejects if nothing is collecting that flow (the collector is in `P2PScreen`), so tests must collect it, too. The client's timeout for this call must stay longer than `ACCEPT_TIMEOUT_MS`.
   Several files or a folder go through `/batch/start` first: the sender posts the whole list (`BatchEntry`), the user approves it once, and the engine then accepts each listed path+size once via `/transfer/start` with `batchId`. Files are sent one after another; `/batch/{id}/finish` ends a batch in which the sender skipped unreadable files. Single files keep the old protocol, so they work with older versions.
3. The response lists chunks the receiver already has; four workers send the rest to `/transfer/{id}/chunk/{index}` with a SHA-256 header. `ChunkAck.fatal` means do not retry. A session with no chunks for `SESSION_IDLE_TIMEOUT_MS` is closed; its meta stays for resume.

**Encrypted transfer** (`secure/`, optional per send, forced by the "Her zaman şifreli" setting):
- `NoiseXX` implements Noise_XX_P256_AESGCM_SHA256 literally; do not "improve" it. Handshake: `/secure/hello`, `/secure/auth`. Everything after that goes through `/secure/rpc` as an `RpcHeader` plus body, and `P2PServer.dispatchSecure` calls the same `on…` callbacks as plain HTTP with `encrypted = true`. A new `SecureLink` is made per transfer.
- First contact compares a 6-digit `PairingCode` on both screens (`PairingPrompts`, shown by `PairingScreen` in `P2PScreen`). The receiver commits to its nonce first; without that an attacker could search for a matching code. `TrustStore` keeps this device's key and verified peers in the settings.
- Never fall back to plain HTTP: `openRoute` throws, resumed transfers keep `PendingTransfer.encrypted`, and with the setting on `acceptTransfer`/`acceptBatch` reject plain requests. A verified peer whose key changed is refused until the user deletes it in settings.
- The sender ID in a request must equal the ID proven in the handshake.
- `P256` is `expect`/`actual`: JVM/Android use JCA directly, because cryptography-kotlin needs `AlgorithmParameters "EC"` (API 26+, minSdk is 24). The packaged desktop runtime needs the `jdk.crypto.ec` module, which `suggestRuntimeModules` does not list.

**Resume** depends on these invariants:
- `ReceiverSession` flushes data *before* appending the chunks to `<file>.p2p.meta` (`P2PMETA3` format). Data goes to `<file>.p2ppart`; `finish()` renames it to the real name once complete, picking a free name if it was taken meanwhile. `P2PMETA2` marks partials of older versions, which used the real name; only those may be migrated from the real name, otherwise a file already there is not ours. Both happen in batches (16 MB, or on completion/close), so a crash only loses the last batch. Files under 4 MB (`SMALL_FILE_BYTES`) are neither flushed nor given a meta while in progress; the meta is written only if the session closes unfinished, so `chooseTarget` must also check active sessions. On reopen it drops entries beyond the file's end and re-hashes the last four chunks.
- The meta file is read only by `PartialMeta.read`. `PartialStore` (`partials.json` in the app data folder) remembers where partial files are, for the list on the receive page; it deletes only files with a valid meta.
- File ID, total size and chunk size must all match to resume; otherwise the engine picks a new name (`ad (1).ext`) and never overwrites.
- On the sender, `PendingTransferStore` writes the entry when a transfer starts and removes it on success, so it survives a crash. For batches, `SentLog` appends a fingerprint (location, size, modification time) per sent file, so after a resume only new, changed and missing files are sent; `sentBytes` is for display only. JVM Preferences limits values to 8 KB, so `PreferencesStore` splits longer values into parts.

## Gotchas

- Colours come from `P2PColors` (light/dark palettes in `ui/Theme.kt`). On lime use `OnLime`, never `Ink`, which turns light in dark mode; green text uses `Accent`, green fills use `Green`.
- Pages detect done/failed by the `✅`/`❌` prefix of `transferStatus`/`receiveStatus`; `plainStatus` strips it for display.
- The UI recognises cancellation by checking whether the error message contains "iptal" (`failureStatus` in `UiState.kt`), so rewording those messages changes behaviour.
- Ports and size limits live in `P2PConfig`, but `setup-firewall.ps1` repeats the ports, and its rule names must match `FirewallManager.jvm.kt`.
- Coroutine code rethrows `CancellationException` (see `safeCall` in `PeerApi`); don't replace it with plain `runCatching`.
- Close a `ReceiverSession` under `sessionMutex` *before* removing it from the maps (`closeLocked`); otherwise a reconnecting sender opens a second session on the same file.
- Unless the sender chose encryption, traffic is plain HTTP; discovery and `/ping` always are. Incoming names and paths are untrusted and must go through `PathSanitizer` (it also renames `.p2p.meta`/`.p2ppart`, which a sender could otherwise use to forge a resume record and overwrite a file); the accept dialog must show `savedPath()`, the name actually written. Read request bodies only through `readAtMost`.
- Repeated refused or unanswered requests and wrong pairing codes are slowed per IP by `RequestLimiter`.
- Folder sending is unavailable on iOS (`rememberSendFolderPicker` returns null, which hides the button).
- Tests must not touch the user's real settings: give `SettingsManager` a `MemoryStore` or a `PreferencesStore` on a temporary node, and `DiscoveryViewModel` its own data folder with `startNetwork = false` (see `ResumeFromUiTest`).
- iOS needs Apple's Multicast Networking entitlement for UDP discovery (otherwise use manual IP), and its server is suspended in the background.
