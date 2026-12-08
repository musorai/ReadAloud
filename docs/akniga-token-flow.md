# akniga.org Audio Access Flow

Captured live on 2026-12-05 against akniga.org (bid 103663 "Ежик Пушок", bid 2653 "Ежик в тумане").
Fixtures recorded from these sessions live in `app/src/test/fixtures/akniga/`.

This document is the reference for `AknigaHttpClient` (the session: cookies,
security key, player token, book data) and `AknigaCrypto` (the `res` blob
decryption). The site runs a custom PHP app behind DDoS-Guard; there is no
public API.

## Policy note

akniga.org's robots.txt disallows `/ajax/` for all user-agents. This flow is for personal
use only, with minimal request volume (2s throttle, single-threaded), and no content is
redistributed. The source can be disabled in Settings without affecting the rest of
the app.

## Flow overview

```
1. GET  https://akniga.org/{slug}            -> cookies, LIVESTREET_SECURITY_KEY, data-bid, JSON-LD
2. POST https://akniga.org/ajax/player/token -> { "token": "..." }
3. POST https://akniga.org/ajax/b/{bid}      -> { "res": "...", "srv": "...", "items": [...], ... }
4. Decrypt res                               -> audio URL (single MP3 per book)
5. Stream/download from r1.akniga.club
```

## Required headers (step 2 and 3)

Without these, the server answers "Hacking attemp!" (step 2) or nginx 403 (step 3):

```
User-Agent: <realistic browser UA>
Referer:    https://akniga.org/{slug}   (the book page URL)
Origin:     https://akniga.org          (required on POST - without it, /ajax/b/ 403s)
X-Requested-With: XMLHttpRequest
Sec-Fetch-Mode: cors
Sec-Fetch-Site: same-origin
Cookie:     <session cookies from step 1, persisted across requests>
```

## Step 1: book page

- The page HTML defines `LIVESTREET_SECURITY_KEY = '<32 hex chars>'` in an inline script.
  The same key was observed on the search page and the book page within one cookie session.
  Treat it as session-scoped; re-fetch if a request fails with the "hacking" error.
- The numeric book id is in `data-bid="{bid}"` (also present in search result cards).
- JSON-LD (`<script type="application/ld+json">`, second block, `@graph` array, `@type: Book`)
  carries: `name`, `url`, `description`, `inLanguage`, `image` (1200x cover), `genre`,
  `author.name`, `aggregateRating`.

## Step 2: player token

```
POST /ajax/player/token
Content-Type: application/x-www-form-urlencoded

bid={bid}&ts={epochMillis}&security_ls_key={key}
```

Response: `{"token":"<base64>","sMsgTitle":"","sMsg":"","bStateError":false}`

The token base64-decodes to `{bid}|{random}|{timestamp}|{hash}`. Both this
and the next step are POSTs with the headers above (`Origin` and
`X-Requested-With` included); a GET does not work.

## Step 3: book data

```
POST /ajax/b/{bid}
Content-Type: application/x-www-form-urlencoded

bid={bid}&token={token}&hls=false&security_ls_key={key}
```

`hls=false` returns the MP3 transport (`res` field). `hls=true` returns encrypted HLS
(`hres`) - not needed for this app since ExoPlayer streams progressive MP3.

Response fields (verified):

```json
{
  "res": "{\"ct\":\"<base64>\",\"iv\":\"<32 hex>\",\"s\":\"<16 hex>\"}",   // encrypted URL blob (string)
  "srv": "https://r1.akniga.club/s/",
  "title": "Сергей Козлов - Ежик в тумане",        // "Author - Title"
  "titleonly": "Ежик в тумане",
  "author": "Сергей Козлов",
  "performer": "Сергей Козлов",
  "slug": "kozlov-sergey-ezhik-v-tumane",
  "version": 1,
  "bookurl": "https://akniga.org/{slug}",
  "preview": "https://akniga.org/uploads/.../100x100crop.jpg",
  "items": [                                        // array, or JSON string in some responses
    {"file": 1, "title": "01Yozhik v tumane", "time": 240, "duration": 240,
     "durationhms": "04:00", "time_from_start": 0, "time_finish": 240},
    ...
  ],
  "sMsgTitle": "", "sMsg": "", "bStateError": false
}
```

**Chapters are time offsets in ONE MP3 per book**, not separate files. Each item's
`time_from_start`/`time_finish` (seconds) locate the chapter inside the single file.
The player maps items to chapter ranges; playback uses seek/clipping within the file.

## Step 4: decrypting `res`

The site's player decrypts `res` via `plh.getHres()` (obfuscated block preserved at
`app/src/test/fixtures/akniga/plh-obfuscated-block.js`). Reverse-engineered algorithm,
verified against live data on 2026-12-05:

1. Parse `res` (a JSON string): `{ct: base64 ciphertext, iv: hex, s: hex salt}`.
2. Passphrase candidates, tried in this order (decoded from the obfuscated `plh` object):
   - `5Z7EGM9MaLvAlAWi69U4fzW4` (the one that works for current live data)
   - `ymXEKzvUkuo5G03.1C159BD535E9793`
   - `EKxtcg46V`
3. Key derivation (CryptoJS OpenSSL EvpKDF, MD5, 1 iteration, salt = `s`):
   ```
   D1 = MD5(passphrase_utf8 || salt)          // 16 bytes
   D2 = MD5(D1 || passphrase_utf8 || salt)    // 16 bytes
   D3 = MD5(D2 || passphrase_utf8 || salt)    // 16 bytes
   key = D1 || D2                              // 32 bytes -> AES-256
   iv  = D3                                    // 16 bytes (equals res.iv)
   ```
4. `plaintext = AES-256-CBC/PKCS7( base64_decode(ct), key, iv )`
5. Plaintext is a JSON string containing the URL:
   `"https://r1.akniga.club/s/b/{bid}/{slug}.mp3?res={token}&expires={unix}&k=2"`

Verification commands (Node harness used for the capture):
```
npm install crypto-js   # in a temp dir
node harness-that-evals-plh-block-and-calls-getHres
```
The Python equivalent (openssl) is in the git history of this investigation; the Kotlin
implementation is `AknigaCrypto`.

## Step 5: audio URL

- URL format: `{srv}b/{bid}/{slug}.mp3?res={signed}&expires={unix}&k=2`
- Verified streaming: HTTP 206 with Range requests, audio/mpeg, 192 kbps MP3.
- `expires` was ~30 days out at capture time; refresh book data if a URL 403s.
- No special headers needed on the CDN beyond a browser UA + Referer (tested).

## Failure ladder

1. Token flow fails (403/"Hacking attemp!"/DDoS-Guard challenge) -> error on the book
   page with "Open on akniga.org" (browser fallback; the site's own player works there).
2. Decryption fails (passphrase rotated by a site update) -> same browser fallback.
3. Chronic DDoS-Guard fingerprint blocking (JA3) -> out of MVP scope; revisit WebView.

## Session handling in the app (`AknigaHttpClient`)

- Cookies and the security key live in one `ScraperCookieJar` per site, in
  memory only. Nothing about the akniga session is persisted.
- Two mutexes with a fixed order: the session mutex serializes the
  token/book-data flows; the throttle mutex serializes the 2s minimum gap
  and is never acquired while holding the session mutex (the v0.0.1/0.0.2
  deadlock was the same non-reentrancy with one mutex self-nested).
- Requests go through `Call.await()` with a per-call timeout; cancelling the
  calling coroutine cancels the OkHttp call.
- Session recovery (H26): a non-JSON body, a "Hacking" answer or a
  key-rotated answer resets the security key and retries once, still inside
  the session lock. Two session failures raise the last error.
- `bStateError` is a real refusal, not a session problem: `AknigaRefusalException`
  carries the site's `sMsg` text and nothing is retried.
- Any non-cancellation failure invalidates the session (cookies and key), so
  the next request starts from a fresh book page. A failure is never cached
  as an empty result.
- Listing pages (search, section, updated) run unlocked but pass through the
  throttle. Subscription-only cards ("Подписка") are excluded from search,
  series and updated listings.

## Fragility notes

- The passphrases are constants inside a cached template JS file
  (`/application/tmp/templates/cache/ak/{hash}.js`). A site redeploy can rotate them.
  `AknigaCrypto` tries all three candidates and the UI falls back to the browser on failure.
- DDoS-Guard challenges are commonly TLS-fingerprint based; OkHttp's handshake differs
  from a browser's. If challenges start appearing, header tweaks will not fix it.
- The search page renders result cards with `data-bid` and plain `<a href>` book links
  (contrary to earlier research notes); selectors: `div[class*="pageBooks"]`,
  `h2.caption__article-main`, `img.topic`, `a.section__title`.
- Pagination: `/search/books/page{N}/?q={query}`.
- Genre values that 500 on LibriVox are irrelevant here; akniga genres come from
  `/sections/` and JSON-LD `genre` fields.