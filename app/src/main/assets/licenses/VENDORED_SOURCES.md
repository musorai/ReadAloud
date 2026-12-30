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
| `app/src/main/assets/reader/foliate-js/*.js` and its `LICENSE` | https://github.com/johnfactotum/foliate-js | `78914aef4466eb960965702401634c2cb348e9b1` | `MIT` | John Factotum | Verbatim, unminified 14-file subset from the measured upstream tarball, never npm | 2026-12-30 | 0 / T24 (bundled) | `MIT.txt` |
| `app/src/main/assets/reader/foliate-js/vendor/zip.js` | https://github.com/gildas-lormeau/zip.js | `0e83f8178d26e24ca684c9520085be02a1acf4c3` (`v2.8.22`, foliate lockfile) | `BSD-3-Clause` | Gildas Lormeau | Verbatim minified member; full stripped-banner notice restored in `THIRD_PARTY_NOTICES.txt` | 2026-12-30 | 0 / T24 (bundled) | `BSD-3-Clause.txt` |
| `app/src/main/assets/reader/foliate-js/vendor/fflate.js` and `vendor/LICENSE-fflate` | https://github.com/101arrowz/fflate | `d3243651cb142e3e04f3e4bc037b9e985878f444` (`v0.8.2`, foliate lockfile) | `MIT` | Arjun Barrett | Verbatim minified member plus its separately pinned full upstream license | 2026-12-30 | 0 / T24 (bundled) | `MIT.txt` plus bundled `vendor/LICENSE-fflate` |
| `io.legere:pdfiumandroid:2.0.3` and PDFium | https://github.com/johngray1965/PdfiumAndroidKt | `92e6e42e2b886eb238a03b3574507b3d926e5cb5` (`2.0.3` tag) | `Apache-2.0` and PDFium `BSD-3-Clause` | Bekket McClane, Bartosz Schiller, John Gray; PDFium Authors | Planned dependency only; pinned Apache/PDFium notices included, no binary bundled | 2026-12-30 | 1A (planned / not bundled) | Full texts in generated `THIRD_PARTY_NOTICES.txt` |
| Font binaries under `app/src/main/assets/fonts/` | Per-font upstream URL required before bundling | Per-font commit and binary hash required by E4 | `OFL-1.1` where verified | Per-font copyright/RFN notice; `NOASSERTION` until measured | Unmodified binaries only unless the font's RFN terms permit a renamed derivative | 2026-12-29 | 1B (planned) | `OFL-1.1.txt` |
| BookOrbit integration | https://github.com/bookorbit/bookorbit | Protocol reference `179e988cc49f47ab3c96a8ddf60c7d7bba61c32e`; no source vendored | Not applicable to clean-room ReadAloud code | No BookOrbit copyright assignment asserted | Clean-room DTO/client from wire behavior; zero server/web/plugin/type source copied | 2026-12-29 | 1+ (planned) | None |

## T24 measured reader pins

The foliate-js tarball is
`https://codeload.github.com/johnfactotum/foliate-js/tar.gz/78914aef4466eb960965702401634c2cb348e9b1`,
3,802,771 bytes, SHA-256
`4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38`.
The 14 JavaScript files plus two license texts below are the complete generated
reader tree; every other archive member is excluded. Total uncompressed size is
257,304 bytes and the measured per-file-gzip sum is 75,536 bytes.
`tools/fetch_foliate.py --verify` enforces the 550,000-byte uncompressed and
200,000-byte compressed budgets and never uses the network.

| Generated path | Bytes | SHA-256 |
|---|---:|---|
| `app/src/main/assets/reader/foliate-js/view.js` | 22,850 | `e0093af921feb03bb58fb51aeedc321fa108a4158d215f6913ecf7925415c945` |
| `app/src/main/assets/reader/foliate-js/epub.js` | 43,685 | `dfe347495039e9b5991478986ec6b7713cf9efbcd8f475a77ef7b967c5176298` |
| `app/src/main/assets/reader/foliate-js/epubcfi.js` | 13,233 | `e1a688ad5c84bf31f33cef467f92c7a6d060a0f17ec37c1d3c048e9c7b1cf645` |
| `app/src/main/assets/reader/foliate-js/paginator.js` | 44,222 | `51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea` |
| `app/src/main/assets/reader/foliate-js/fixed-layout.js` | 12,008 | `7aee1d15d8e0479b8a6c59a20304b250dafc4c7dc158147a2b2c6bed9e180b4c` |
| `app/src/main/assets/reader/foliate-js/mobi.js` | 47,716 | `016526df13a9f11ee6671a8c74346e1cf41fe6bdfe50165fdcbf744f015694f3` |
| `app/src/main/assets/reader/foliate-js/fb2.js` | 12,273 | `09a7890bf191f1b6c6dd435fae2868b86c75e73e00731b0051c02f2a998a180a` |
| `app/src/main/assets/reader/foliate-js/comic-book.js` | 1,811 | `7f3bf77561ca77300d5244015fcb1f73805787db246928074dc49fb56c88762e` |
| `app/src/main/assets/reader/foliate-js/overlayer.js` | 7,051 | `d3d3396e3083277ccbd4f17c407621159b22a407107e43ce75ca3014578094fb` |
| `app/src/main/assets/reader/foliate-js/progress.js` | 4,255 | `544f5e90babc0cb31c5caf971a5f06dd6249ec06600cb62f672fa7179811fde1` |
| `app/src/main/assets/reader/foliate-js/text-walker.js` | 1,531 | `4ad740ab6142b5be428700ef4d270253cef6649cf6e047ae7d2698a7aec65e92` |
| `app/src/main/assets/reader/foliate-js/footnotes.js` | 4,161 | `d377b45d2ac05290c42873612ec0a92e640938e8be8ed850a467133a883388de` |
| `app/src/main/assets/reader/foliate-js/vendor/zip.js` | 36,512 | `2a0d43157e4a447c6e43351225758795b75a33e8dfec10c6767248df2182949a` |
| `app/src/main/assets/reader/foliate-js/vendor/fflate.js` | 3,857 | `e63bcc21f83a43e5f71d5cbefd351ff4d4dbd57bef8b29ad65c8bd65752f6e6b` |
| `app/src/main/assets/reader/foliate-js/LICENSE` | 1,070 | `b621ffc351fe263bc9b09dd0bc1c9332fda9c462a3904c1e4f0b4d3236b9c28c` |
| `app/src/main/assets/reader/foliate-js/vendor/LICENSE-fflate` | 1,069 | `805f6cb28bb8b6d3a0badd83c93bccd9671fa01a3b4b92b7042b0743325ac243` |

Additional pinned notice inputs, used only when regenerating (never by
`--check`), are the Apache 2.0 text at
`https://www.apache.org/licenses/LICENSE-2.0.txt` (11,358 bytes, SHA-256
`cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30`)
and PdfiumAndroidKt's `LICENSE` at commit
`92e6e42e2b886eb238a03b3574507b3d926e5cb5` (2,207 bytes, SHA-256
`13e8fdb36fc223674bd508fa84b19fc1a2a40cccef260c37a17dfed0c8f2aa34`).
The latter carries both the Apache attribution and the PDFium BSD notice.

## T24 generated notice outputs

| Generated path | Bytes | SHA-256 / offline identity check |
|---|---:|---|
| `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt` | 59,947 | `01cb4574b34c0b06af26f4210da8b69c6c264f01a17d47704381e64166420d12` |
| `app/src/main/assets/licenses/AGPL-3.0.txt` | 34,523 | `0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0` |
| `app/src/main/assets/licenses/GPL-3.0.txt` | 35,149 | `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986` |
| `app/src/main/assets/licenses/VENDORED_SOURCES.md` | Root-document size | Byte-identical to root `VENDORED_SOURCES.md`; a digest cannot be embedded in this self-referential copy |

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
