# Licensing decision

## Sole-holder grant

On **2026-12-29**, owner **Yury Yudin** locked decision D1 and confirmed in
interview 44 that every original `Yury Yudin` and `T3 Code` commit is his own
work, with no unconsented external contributor. The internal evidence is
`reference/owner-interview-log.json`, item 44. The original ReadAloud client
and future S1/S2 source therefore carry this grant:

- SPDX identifier: **`AGPL-3.0-only`** (version 3 only, not a later-version option)
- Copyright: **Copyright (c) 2026 Yury Yudin**
- Root license: [`LICENSE`](LICENSE), the unmodified GNU AGPL version 3 text

The contributor check used `git shortlog -sne --all` and found only
`Yury Yudin <yuri.yudin@gmail.com>` and
`T3 Code <t3code@users.noreply.github.com>`. Both identities are the sole
owner's. No alternative license shape or additional consent is implied.

The previous root GPL text had SHA-256
`3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`.
It remains byte-for-byte in both `LICENSES/GPL-3.0.txt` and
`LICENSES/GPL-3.0-or-later.txt`; changing the root grant does not relabel an
upstream file. The planned SPDX batch adds headers only after the final
manifest review and preserves every existing upstream notice.

## Upstream exceptions

Lirelle and Absorb-derived ports keep **`GPL-3.0-or-later`**, their upstream
copyright notices, and dated modification notices. Absorb's section 7
additional permission is preserved verbatim in
`LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt` and extended project-wide to all
recipients in respect of ReadAloud modifications. It never removes source or
notice obligations. MIT, BSD-3-Clause, OFL-1.1, Apache-2.0, and other upstream
material remains under its own verified terms as recorded in
[`VENDORED_SOURCES.md`](VENDORED_SOURCES.md).

BookOrbit integration is clean-room: no BookOrbit server, web-client, plugin,
type-package, or `ADDITIONAL_TERMS.md` source is copied. ReadAloud is not
affiliated with or endorsed by BookOrbit or the other named upstream projects.

## Exact source offer

Every published phone release offers Corresponding Source beside the APK at:

`https://github.com/musorai/ReadAloud/releases/download/<tag>/readaloud-<tag>-source.tar.gz`

`<tag>` is the exact release tag `v<versionName>`, used exactly once in each
path component. A mutable repository or branch URL is not a substitute. The
archive is built from that tag and accompanied by its SHA-256. Future S1/S2
network services apply the same exact-release rule on every page, including
login and pairing; dirty or non-tag builds must identify themselves as not an
exact release and publish their own modified Corresponding Source.
