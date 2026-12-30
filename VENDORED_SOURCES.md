# Vendored source and license provenance

This registry distinguishes the license-text cache from code actually bundled.
Rows marked **planned** are not yet bundled; their pins are contracts for the
owning phase, not claims that an asset already exists. No upstream holder or
license is inferred from a repository label alone.

## Source registry

| Component / globs | URL | Commit | SPDX | Holder(s) | Port method | Date | Phase | LICENSES path |
|---|---|---|---|---|---|---|---|---|
| ReadAloud original source; exact files enumerated by the T23 manifest | https://github.com/musorai/ReadAloud | `5ed968c5e7882cb8d07c896609e90a8447adfb60` (consent-audit base) | `AGPL-3.0-only` | Yury Yudin | Original; sole-holder interview 44 | 2026-12-29 | 0 | `AGPL-3.0-only.txt` |
| Lirelle reader/policy files selected by later plans | https://github.com/lirelle-reader/lirelle | `72ac05c48cdddbd63ab352022d4e90837d11a1d6` | `GPL-3.0-or-later` | Upstream per-file notices; no blanket holder asserted | Planned selective Kotlin/JS ports; preserve notices and add dated modifications | 2026-12-29 | 1+ (planned) | `GPL-3.0-or-later.txt` |
| Absorb media-overlay/sleep/policy slices selected by later plans | https://github.com/pounat/absorb | `12021f85a322f7e366d71ddaaef190ba9b310dc0` | `GPL-3.0-or-later` with section 7 permission | Nathan Poulson and any per-file upstream co-authors | Planned Dart-to-Kotlin adaptation; preserve notices; clean-room HTTP/UI | 2026-12-29 | 0+ (planned) | `GPL-3.0-or-later.txt`; `ABSORB_ADDITIONAL_PERMISSION.txt` |
| `app/src/main/assets/reader/foliate-js/*.js` and its `LICENSE` | https://github.com/johnfactotum/foliate-js | `78914aef4466eb960965702401634c2cb348e9b1` | `MIT` | John Factotum | Planned verbatim, unminified vendoring from upstream tarball, never npm | 2026-12-29 | 0 / T24 (planned) | `MIT.txt` |
| `app/src/main/assets/reader/foliate-js/vendor/zip.js` | https://github.com/gildas-lormeau/zip.js | `0e83f8178d26e24ca684c9520085be02a1acf4c3` (`v2.8.22`, foliate lockfile) | `BSD-3-Clause` | Gildas Lormeau | Planned verbatim subset; restore full stripped-banner notice | 2026-12-29 | 0 / T24 (planned) | `BSD-3-Clause.txt` |
| `app/src/main/assets/reader/foliate-js/vendor/fflate.js` | https://github.com/101arrowz/fflate | `d3243651cb142e3e04f3e4bc037b9e985878f444` (`v0.8.2`, foliate lockfile) | `MIT` | Arjun Barrett | Planned verbatim subset; retain copyright and full MIT notice | 2026-12-29 | 0 / T24 (planned) | `MIT.txt` plus fflate's own notice in T24 |
| Font binaries under `app/src/main/assets/fonts/` | Per-font upstream URL required before bundling | Per-font commit and binary hash required by E4 | `OFL-1.1` where verified | Per-font copyright/RFN notice; `NOASSERTION` until measured | Unmodified binaries only unless the font's RFN terms permit a renamed derivative | 2026-12-29 | 1B (planned) | `OFL-1.1.txt` |
| BookOrbit integration | https://github.com/bookorbit/bookorbit | Protocol reference `179e988cc49f47ab3c96a8ddf60c7d7bba61c32e`; no source vendored | Not applicable to clean-room ReadAloud code | No BookOrbit copyright assignment asserted | Clean-room DTO/client from wire behavior; zero server/web/plugin/type source copied | 2026-12-29 | 1+ (planned) | None |

T24 must append the measured upstream tarball SHA-256, each extracted member
SHA-256, and the final bundled/not-bundled status before its acceptance. A
planned row never satisfies that measurement requirement.

## Official text manifest

The checker parses this table and compares every cached file byte-for-byte by
SHA-256. `--check` reads only this repository and never downloads.

| LICENSES path | URL | Commit / official version | SPDX | Holder(s) | Port method | Date | Phase | SHA-256 |
|---|---|---|---|---|---|---|---|---|
| `LICENSES/AGPL-3.0-only.txt` | https://www.gnu.org/licenses/agpl-3.0.txt | GNU AGPL v3, 2007-11-19; byte-verified mirror `RetRo99/parrot-reader@65c047bb447a2306300ff00ef8bd66eee7e08139` | `AGPL-3.0-only` | Free Software Foundation (license text) | Unmodified official text | 2026-12-30 | 0 | `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0` |
| `LICENSES/GPL-3.0-or-later.txt` | https://www.gnu.org/licenses/gpl-3.0.txt | GNU GPL v3, 2007-06-29; preserved root baseline | `GPL-3.0-or-later` | Free Software Foundation (license text) | Unmodified official text | 2026-12-30 | 0 | `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986` |
| `LICENSES/GPL-3.0.txt` | https://www.gnu.org/licenses/gpl-3.0.txt | GNU GPL v3, 2007-06-29; preserved root baseline | `GPL-3.0-only` for the legacy text identifier | Free Software Foundation (license text) | Unmodified official text | 2026-12-30 | 0 | `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986` |
| `LICENSES/MIT.txt` | https://raw.githubusercontent.com/johnfactotum/foliate-js/78914aef4466eb960965702401634c2cb348e9b1/LICENSE | `78914aef4466eb960965702401634c2cb348e9b1` | `MIT` | John Factotum | Unmodified upstream `LICENSE` | 2026-12-30 | 0 | `b621ffc351fe263bc9b09dd0bc1c9332fda9c462a3904c1e4f0b4d3236b9c28c` |
| `LICENSES/BSD-3-Clause.txt` | https://raw.githubusercontent.com/gildas-lormeau/zip.js/0e83f8178d26e24ca684c9520085be02a1acf4c3/LICENSE | `0e83f8178d26e24ca684c9520085be02a1acf4c3` | `BSD-3-Clause` | Gildas Lormeau | Unmodified upstream `LICENSE` | 2026-12-30 | 0 | `1b7ebc8d7889ed25491484ab2b102370742ca6c0b26650a0c62cc2269b579b84` |
| `LICENSES/OFL-1.1.txt` | https://raw.githubusercontent.com/spdx/license-list-data/67703f3a37fea2bb626dd88c4ac8adb7f8113209/text/OFL-1.1.txt | SPDX `67703f3a37fea2bb626dd88c4ac8adb7f8113209`; OFL 1.1, 2007-02-26 | `OFL-1.1` | `NOASSERTION` for the generic text; each font keeps its own notice | Unmodified official text | 2026-12-30 | 0 | `8eea8287e5876b539670cadb82e99f9a7afddec6f6730811be1daf25d2e9bcfd` |
| `LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt` | https://raw.githubusercontent.com/pounat/absorb/12021f85a322f7e366d71ddaaef190ba9b310dc0/LICENSE | `12021f85a322f7e366d71ddaaef190ba9b310dc0` | `GPL-3.0-or-later` additional permission | Absorb copyright holders | Verbatim substring from `ADDITIONAL PERMISSION UNDER GNU GPL VERSION 3 SECTION 7` through EOF | 2026-12-30 | 0 | `3041e07ed5153287bc08ec7f15aaff3deb9806d5683f635ad431a534438fa4ee` |

The root `LICENSE` is byte-identical to `LICENSES/AGPL-3.0-only.txt` and has
SHA-256 `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0`.
