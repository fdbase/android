# FDBase Mobile

Official pure-native **Android (Kotlin 2 + Jetpack Compose)** and **iOS (Swift 6 + SwiftUI)** clients for **[FDBase](https://github.com/fdbase/fdbase)**, unified around **Tone UI v1.3 (`TN-BRAND-111`)** and the FDBase L2 OpenAPI 3.1 + SSE + L1 Tone IR contracts.

## Architecture Overview

```text
+--------------------------------------+       +--------------------------------------+
|   Pure Native Android (android/)     |       |     Pure Native iOS (ios/)           |
|  - Kotlin 2 + Jetpack Compose        |       |  - Swift 6 (Strict Concurrency)      |
|  - ToneTheme (zero M3 color bleed)   |       |  - SwiftUI + Swift Charts            |
|  - Keystore / Tink + Custom Tabs     |       |  - Keychain + ASWebAuthentication    |
|  - Room cache + Outbox + SSE         |       |  - GRDB.swift WAL + URLSession.bytes |
+------------------+-------------------+       +-------------------+------------------+
                   |                                               |
                   +---- shared/ (Tone UI v1.3 SSOT + Tone IR) ----+
                                           |
                       HTTPS / SPKI Pinning + OIDC PKCE + SSE
                                           v
                       +--------------------------------------+
                       |  FDBase Control Plane (fdbase/fdbase)|
                       |  Go static binary + Standard PG17    |
                       +--------------------------------------+
```

## Key Design Principles

- **100% Pure Native UI**: No React Native, Flutter, or WebView shells for core workflows. Both platforms share deterministic **Tone UI v1.3** design tokens and **L1 Tone IR** golden fixtures while honoring native ergonomics, accessibility, IME handling, and 60/120Hz performance budgets.
- **Zero Embedded Database / Zero Docker**: Mobile clients never embed PostgreSQL or Docker. Local SQLite storage (Room on Android, GRDB.swift on iOS) acts solely as an offline cache and idempotent write outbox synchronized with `fdbased`.
- **Single Source of Truth for Tone UI v1.3**: [`shared/tokens/tone-tokens.json`](shared/tokens/tone-tokens.json) deterministically generates both [`shared/generated/android/ToneTokens.kt`](shared/generated/android/ToneTokens.kt) and [`shared/generated/ios/ToneTokens.swift`](shared/generated/ios/ToneTokens.swift), verified in CI against drift.
- **Native L1 Tone IR Rendering**: Both clients render all **14 L1 Tone IR block kinds** and **9 chart kinds** defined in [`shared/contracts/tone-ir-golden.json`](shared/contracts/tone-ir-golden.json), plus graceful mobile degradation for extension `ui-manifest` entries via `platforms: ["web", "desktop", "mobile"]`.
- **Hardware-Backed Security**: Multi-server onboarding via `fdb://pair` and `/api/v1/capabilities` version-skew checks, OIDC PKCE, hardware Keystore/Tink (Android) & Keychain (iOS), and SPKI certificate pinning for private-LAN self-signed servers.

## Documentation & Constitutions

| Document | Purpose |
| --- | --- |
| [AGENTS.md](AGENTS.md) | Concise AI-Native execution constitution & hard redlines |
| [docs/MOBILE_ARCHITECTURE.md](docs/MOBILE_ARCHITECTURE.md) | Shared mobile architecture, FDBase L2 OpenAPI/SSE contract inventory, security & parity model |
| [docs/TONE_UI_MOBILE_SPEC.md](docs/TONE_UI_MOBILE_SPEC.md) | Tone UI v1.3 (`TN-BRAND-111`) native Compose/SwiftUI token mapping, 14+9 Tone IR spec & static rules |
| [docs/ANDROID_CONSTITUTION.md](docs/ANDROID_CONSTITUTION.md) | Pure native Android engineering constitution (Kotlin 2, Compose, Gradle DAG, Konsist/Roborazzi) |
| [docs/IOS_CONSTITUTION.md](docs/IOS_CONSTITUTION.md) | Pure native iOS engineering constitution (Swift 6, SwiftUI, SwiftPM DAG, Swift Testing/Snapshots) |

## Repository Layout

```text
.
├── docs/                           # Shared architecture, Tone UI spec & Android/iOS constitutions
├── shared/
│   ├── tokens/tone-tokens.json     # Tone UI v1.3 semantic token SSOT (Light + Dark, sRGB/P3)
│   ├── contracts/tone-ir-golden.json # L1 Tone IR golden fixtures (14 blocks + 9 charts + platforms)
│   └── generated/
│       ├── android/ToneTokens.kt   # Deterministically generated Kotlin Compose tokens
│       └── ios/ToneTokens.swift    # Deterministically generated Swift 6 Sendable tokens
├── scripts/
│   ├── generate-tone-tokens.py     # Stdlib-only Kotlin + Swift token generator (--check supported)
│   ├── test_generate_tone_tokens.py # Unit tests for deterministic token generation
│   └── check-mobile-repo.py        # Repo hygiene, links, schemas, token drift & SHA-pinned CI gate
├── android/                        # Pure native Android app & modules (scaffolded in M0)
├── ios/                            # Pure native iOS app & SwiftPM packages (scaffolded in M0)
├── AGENTS.md                       # AI-Native repository constitution
├── VERSION                         # Release version source
└── .github/workflows/ci.yml        # SHA-pinned CI gate (path-filtered Android/iOS, hygiene & CI Gate)
```

## Local Verification

```bash
# Regenerate Kotlin & Swift Tone UI tokens from shared/tokens/tone-tokens.json
python3 scripts/generate-tone-tokens.py

# Run token codegen unit tests
python3 -m unittest scripts/test_generate_tone_tokens.py -v

# Run full repository hygiene, Markdown link, JSON schema, token drift & CI checks
python3 scripts/check-mobile-repo.py
```

## FDBase Open-Source Ecosystem (7-Repo Topology)

| Repository | Role |
| :--- | :--- |
| [`fdbase/fdbase`](https://github.com/fdbase/fdbase) | Core Go control plane, L1/L2 open protocols, 19 built-in L3 modules, Web Studio, `extsdk` & `fdbase-conformance` |
| [`fdbase/desktop`](https://github.com/fdbase/desktop) | Cross-platform Electron thin shell (`< 3,000 LOC`) + native Rust `edge/` daemon (zero embedded PG17/Docker) |
| **`fdbase/mobile`** *(this repo)* | Pure-native Android (Kotlin 2 + Compose) & iOS (Swift 6 + SwiftUI) clients with native 14+9 L1 Tone IR |
| [`fdbase/plugins`](https://github.com/fdbase/plugins) | Official Gold-certified cloud code plugins (7 IM channels & 3 enterprise KB connectors) |
| [`fdbase/templates`](https://github.com/fdbase/templates) | Official zero-code industry templates & pure-JSON OKLCH Tone UI v1.3 themes |
| [`fdbase/registry`](https://github.com/fdbase/registry) | Ed25519-signed ecosystem catalog (`https://fdbase.com/registry/index.json`) |
| [`fdbase/site`](https://github.com/fdbase/site) | Official website (`https://fdbase.com`) & Cloudflare R2 edge gateway (`/releases/*` & `/registry/*`) |

## License

Licensed under the **[FDBase Open Source License](LICENSE)** (Apache License 2.0 with Additional Conditions) by **Ningbo Xinghe Chuangzhi Technology Co., Ltd. (宁波星核创智科技有限公司)**. Free for personal use, single-organization internal deployment, and single-client delivery with official branding preserved; white-labeling, multi-tenant SaaS hosting, or OEM repackaging requires a [Commercial License](COMMERCIAL_LICENSE.md). See [TRADEMARK.md](TRADEMARK.md) and [NOTICE](NOTICE).
