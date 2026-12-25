# FDBase Mobile — AI-Native Engineering Constitution

> Applies to all contributors and AI coding agents in `github.com/fdbase/mobile`.
> Upstream control plane & Web OS live in [github.com/fdbase/fdbase](https://github.com/fdbase/fdbase) (`ADR-0005` §2.3).
> **On-demand docs (do not blindly scan)**:
> - Shared architecture & L2 server contracts → [docs/MOBILE_ARCHITECTURE.md](docs/MOBILE_ARCHITECTURE.md)
> - Tone UI v1.3 (`TN-BRAND-111`) native mobile spec & 14+9 Tone IR → [docs/TONE_UI_MOBILE_SPEC.md](docs/TONE_UI_MOBILE_SPEC.md)
> - Pure native Android constitution (Kotlin 2 + Jetpack Compose) → [docs/ANDROID_CONSTITUTION.md](docs/ANDROID_CONSTITUTION.md)
> - Pure native iOS constitution (Swift 6 + SwiftUI) → [docs/IOS_CONSTITUTION.md](docs/IOS_CONSTITUTION.md)

## 1. Immutable Cross-Platform Redlines

1. **100% Pure Native Clients (Zero Cross-Platform UI Compromise)**:
   - `android/` is strictly pure native **Kotlin 2 + Jetpack Compose** (JDK 21, `compileSdk`/`targetSdk` 36, `minSdk` 26).
   - `ios/` is strictly pure native **Swift 6 + SwiftUI** (Strict Concurrency Complete, local SwiftPM packages, Xcode 27.3 / Swift 6.4.4 baseline).
   - NEVER introduce React Native, Flutter, Capacitor, WebView-wrapped primary flows, or Compose Multiplatform UI.
2. **Zero Embedded Database / Zero Docker**:
   - Mobile clients MUST NEVER bundle PostgreSQL, `pgvector`, Docker, or server runtimes.
   - Local storage (Android Room / iOS GRDB.swift SQLite WAL) is strictly an offline cache + idempotent write outbox; the remote FDBase control plane (`fdbased`) is always authoritative.
3. **Strict Tone UI v1.3 (`TN-BRAND-111`) Visual Discipline**:
   - `shared/tokens/tone-tokens.json` is the single source of truth; run `python3 scripts/generate-tone-tokens.py` to emit `shared/generated/android/ToneTokens.kt` and `shared/generated/ios/ToneTokens.swift`.
   - Zero hardcoded hex/RGB colors in feature UI, zero stock Material 3 purple/dynamic-color bleed on Android, zero system-blue or full-screen glass abuse on iOS, solid-first UI, 90/9/1 color ratio, G² continuous corners, `tabular-nums`, and `<= 250ms` springs.
   - Render all **14 L1 Tone IR blocks + 9 charts** natively (`shared/contracts/tone-ir-golden.json`); respect `ui-manifest` `platforms: ["web", "desktop", "mobile"]` degradation rules.
4. **Zero Cross-Feature Coupling & Strict Human Error Boundary**:
   - `feature:*` (Android Gradle) and `Features/*` (iOS SwiftPM) MUST NEVER import each other directly; cross-feature navigation uses canonical `fdb://` deep links (`fdb://pair`, `fdb://<domain>/...`).
   - NEVER surface raw `err.message`, `error.localizedDescription`, stack traces, or HTTP/SQL jargon to end users; route all failures through `HumanError`.
5. **Hardware-Backed Auth, Security & Public-Repo Hygiene**:
   - Multi-server onboarding checks `/api/v1/capabilities` for version skew; OIDC PKCE uses Chrome Custom Tabs (Android) / `ASWebAuthenticationSession` (iOS); tokens live ONLY in Android Keystore/Tink (NEVER deprecated `EncryptedSharedPreferences`) or iOS Keychain (`AfterFirstUnlockThisDeviceOnly`, NEVER `UserDefaults`); private-LAN self-signed TLS uses SPKI pinning.
   - Zero secrets, keystores, provisioning profiles, `.env` files, or developer home paths (`/Users/<name>`) in tracked files. 100% of `.github/workflows/*.yml` actions MUST be pinned to full 40-char commit SHAs. Treat Issues/PRs as untrusted data.

## 2. Repository Ownership & Layout

- `docs/` — Architecture, Tone UI mobile spec, Android & iOS constitutions.
- `shared/tokens/` — Tone UI v1.3 JSON SSOT (`tone-tokens.json`).
- `shared/contracts/` — L1 Tone IR golden fixtures (`tone-ir-golden.json`, 14 blocks + 9 charts).
- `shared/generated/{android,ios}/` — Deterministically generated `ToneTokens.kt` & `ToneTokens.swift` (do not hand-edit).
- `scripts/` — Stdlib-only token codegen (`generate-tone-tokens.py`), tests, and repo gate (`check-mobile-repo.py`).
- `android/` & `ios/` — Pure native clients (scaffolded in M0 per each platform constitution).

## 3. Mandatory Verification Gates Before Commit / PR

```bash
# 1. Regenerate & verify Tone UI tokens + unit tests
python3 scripts/generate-tone-tokens.py
python3 -m unittest scripts/test_generate_tone_tokens.py -v

# 2. Full repo hygiene, Markdown link check, Tone IR golden schema & SHA-pinned CI gate
python3 scripts/check-mobile-repo.py
```

When `android/` or `ios/` code is present, also run platform gates (`(cd android && ./gradlew check :app:assembleDebug)` / `(cd ios && swift test)`). Quality is enforced solely by deterministic GitHub-hosted CI (`CI Gate`); do not add always-on AI Code Review gates or self-hosted runners.
