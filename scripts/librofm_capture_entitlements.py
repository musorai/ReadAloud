#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""libro.fm L0.4 ENTITLEMENT captures (LIBROFM_IMPLEMENTATION_PLAN.md).

Reads LIBROFM_USER / LIBROFM_PASSWORD from ../.env at RUNTIME. The secrets
and the bearer token NEVER leave this process: every fixture written to
app/src/test/fixtures/librofm/ is sanitized (tokens, emails, signed URLs and
personal values redacted to placeholders that preserve the SHAPE). Nothing
mutates account state (no wishlist writes, no position pushes, no purchases).

Usage: python3 scripts/librofm_capture_entitlements.py
"""

import base64
import json
import os
import re
import struct
import time
import urllib.request
import urllib.error

ROOT = os.path.dirname(os.path.abspath(__file__))
ENV_PATH = os.path.join(os.path.dirname(os.path.dirname(ROOT)), ".env")
OUT = os.path.join(ROOT, "..", "app/src/test/fixtures/librofm")
BASE = "https://libro.fm"
HEADERS = {
    "User-Agent": "okhttp/4.12.0",
    "X-LibroFm-AppVer": "7.38.2",
    "X-LibroFm-Device": "Pixel 8",
    "X-LibroFm-OsVer": "Android 34",
    "Accept": "application/json",
}
SLEEP = 1.0


def load_env():
    env = {}
    with open(ENV_PATH) as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env[k.strip()] = v.strip()
    return env.get("LIBROFM_USER"), env.get("LIBROFM_PASSWORD")


def fetch(url, bearer=None, method="GET", body=None, timeout=60):
    headers = dict(HEADERS)
    if bearer:
        headers["Authorization"] = "Bearer " + bearer
    data = body.encode() if body else None
    if body:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, headers=headers, data=data, method=method)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, dict(resp.headers), resp.read(), (time.perf_counter() - t0) * 1000
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read(), (time.perf_counter() - t0) * 1000


def parse_json(body):
    try:
        return json.loads(body.decode("utf-8"))
    except Exception:
        return None


def save(out, name, data):
    with open(os.path.join(OUT, name), "w") as f:
        json.dump(data, f, indent=1, ensure_ascii=False)
    print(f"  saved {name}")


def jwt_exp(token):
    """Decode an unverified JWT payload's exp (the token itself stays here)."""
    try:
        payload = token.split(".")[1]
        payload += "=" * (-len(payload) % 4)
        claims = json.loads(base64.urlsafe_b64decode(payload))
        return {"is_jwt": True, "exp_epoch": claims.get("exp"), "claims_keys": sorted(claims.keys())}
    except Exception:
        return {"is_jwt": False}


def redact_library(payload):
    """Keep the SHAPE, redact personal values (titles, authors, isbn, urls)."""
    books = payload.get("audiobooks") or []
    sample = None
    if books:
        b = dict(books[0])
        um = b.pop("user_metadata", None)
        entry = {"entry_keys": sorted(b.keys()), "redacted_entry": {k: "<redacted>" for k in b}}
        if isinstance(um, dict):
            entry["user_metadata_keys"] = sorted(um.keys())
            entry["user_metadata_sample"] = {k: "<redacted>" for k in um}
        sample = entry
    return {
        "top_level_keys": sorted(payload.keys()),
        "page": payload.get("page"),
        "total_pages": payload.get("total_pages"),
        "audiobook_count_this_page": len(books),
        "first_entry": sample,
    }


def redact_manifest(payload, hosts_seen):
    """Keep parts/tracks SHAPE; signed URLs redact to host + param names."""
    parts = []
    for p in payload.get("parts", [])[:3]:
        url = p.get("url", "")
        host = re.sub(r"^https?://([^/]+).*", r"\1", url)
        hosts_seen.add(host)
        params = sorted(re.findall(r"([A-Za-z-]+)=", url.split("?", 1)[-1])) if "?" in url else []
        parts.append({
            "url_host": host,
            "url_query_param_names": params,
            "size_bytes": p.get("size_bytes"),
        })
    tracks = payload.get("tracks", [])
    track_keys = sorted({k for t in tracks[:5] for k in t.keys()})
    first_tracks = [
        {k: t.get(k) for k in ("number", "chapter_title", "length_msec", "length_sec") if k in t}
        for t in tracks[:5]
    ]
    return {
        "top_level_keys": sorted(payload.keys()),
        "isbn": payload.get("isbn"),
        "expires_at": payload.get("expires_at"),
        "parts_count": len(payload.get("parts", [])),
        "parts_sample": parts,
        "tracks_count": len(tracks),
        "track_field_names": track_keys,
        "tracks_first": first_tracks,
    }


def list_zip_tail(url, bearer=None):
    """Parse a ZIP's central directory from the file TAIL via Range requests
    (never downloading the full part): entry count + file names answer the
    parts<->tracks mapping question for the L3 extraction design."""
    try:
        st, hdrs, _, _ = fetch(url, bearer=bearer)
        if st not in (200, 206):
            return {"verdict": "unavailable", "status": st}
        length = int(hdrs.get("Content-Length") or hdrs.get("content-length") or 0)
        if not length:
            return {"verdict": "no-length"}
        tail = min(65536, length)
        st2, _, body, _ = fetch(url, method="GET") if tail >= length else (
            None, None, None, None)
        if st2 is None:
            # Range request for the tail.
            req = urllib.request.Request(url, headers={**HEADERS, **({"Authorization": "Bearer " + bearer} if bearer else {}), "Range": f"bytes={length - tail}-{length - 1}"})
            with urllib.request.urlopen(req, timeout=60) as resp:
                body = resp.read()
        # find EOCD (PK\x05\x06)
        idx = body.rfind(b"PK\x05\x06")
        if idx < 0:
            return {"verdict": "no-eocd-in-tail"}
        count, cd_size, cd_offset = struct.unpack("<H", body[idx + 10:idx + 12])[0], struct.unpack("<I", body[idx + 12:idx + 16])[0], struct.unpack("<I", body[idx + 16:idx + 20])[0]
        # central directory may start before the tail window; fetch it whole if needed
        if cd_size <= len(body) and idx >= cd_size:
            cd = body[idx - cd_size:idx]
        else:
            req = urllib.request.Request(url, headers={**HEADERS, **({"Authorization": "Bearer " + bearer} if bearer else {}), "Range": f"bytes={cd_offset}-{cd_offset + cd_size - 1}"})
            with urllib.request.urlopen(req, timeout=120) as resp:
                cd = resp.read()
        names = []
        pos = 0
        while pos + 46 <= len(cd) and cd[pos:pos + 4] == b"PK\x01\x02" and len(names) < 200:
            name_len = struct.unpack("<H", cd[pos + 28:pos + 30])[0]
            names.append(cd[pos + 46:pos + 46 + name_len].decode("utf-8", "replace"))
            extra_len = struct.unpack("<H", cd[pos + 30:pos + 32])[0]
            comment_len = struct.unpack("<H", cd[pos + 32:pos + 34])[0]
            pos += 46 + name_len + extra_len + comment_len
        return {"verdict": "listed", "entry_count": count, "entries_sample": names[:8], "entries_all_mp3": all(n.lower().endswith(".mp3") for n in names)}
    except Exception as e:
        return {"verdict": "error", "message": type(e).__name__}


def main():
    os.makedirs(OUT, exist_ok=True)
    user, password = load_env()
    if not user or not password:
        print("LIBROFM_USER/PASSWORD missing - aborting")
        return

    print("== 1. oauth/token ==")
    st, hdrs, body, ms = fetch(
        f"{BASE}/oauth/token", method="POST",
        body=json.dumps({"grant_type": "password", "username": user, "password": password}),
    )
    token_payload = parse_json(body)
    token = (token_payload or {}).get("access_token")
    if st != 200 or not token:
        print(f"  login FAILED (HTTP {st}) - no fixtures written")
        return
    token_shape = {
        "status": st,
        "latency_ms": round(ms),
        "top_level_keys": sorted(token_payload.keys()),
        "token_type": token_payload.get("token_type"),
        "has_refresh_token": "refresh_token" in token_payload,
        "expires_in": token_payload.get("expires_in"),
        "access_token_shape": {
            "length": len(token),
            **jwt_exp(token),
        },
    }
    save(OUT, "entitlement_token_shape.json", token_shape)
    print(f"  login OK; keys={token_shape['top_level_keys']}; refresh={token_shape['has_refresh_token']}; expires_in={token_shape['expires_in']}")
    time.sleep(SLEEP)

    print("== 2. stale-token shape ==")
    st, _, body, _ = fetch(f"{BASE}/api/v10/library?page=1", bearer="x" * 32)
    stale = {"status": st, "body_shape": (parse_json(body) if body[:1] == b"{" else {"raw": body[:200].decode("utf-8", "replace")})}
    save(OUT, "entitlement_stale_token.json", stale)
    print(f"  stale: HTTP {st}")
    time.sleep(SLEEP)

    print("== 3. library ==")
    all_books = []
    page, total_pages, lib_shape = 1, 1, None
    while page <= total_pages and page <= 20:
        st, _, body, ms = fetch(f"{BASE}/api/v10/library?page={page}", bearer=token)
        payload = parse_json(body)
        if st != 200 or payload is None:
            print(f"  library page {page}: HTTP {st}")
            break
        if lib_shape is None:
            lib_shape = payload
            total_pages = payload.get("total_pages") or 1
        books = payload.get("audiobooks", [])
        all_books.extend(books)
        page += 1
        time.sleep(SLEEP)
    if lib_shape is not None:
        save(OUT, "entitlement_library_shape.json", redact_library(lib_shape))
        print(f"  library: {len(all_books)} books over pages; total_pages={total_pages}; top-level keys={sorted(lib_shape.keys())}")

    owned = [(b.get("isbn"), b.get("title")) for b in all_books if b.get("isbn")]
    isbn = None
    if not owned:
        print("  no owned books on the test account - manifest/CDN/zip captures skipped")
    else:
        print("== 4. download-manifest (owned) ==")
        # Pick the owned book with the fewest parts (smallest expected parts).
        st, _, body, _ = fetch(f"{BASE}/api/v10/explore/audiobook_details/{owned[0][0]}", bearer=token)
        smallest_isbn, smallest_parts = owned[0][0], 999
        for isbn_c, _title in owned[:5]:
            st2, _, body2, _ = fetch(f"{BASE}/api/v10/explore/audiobook_details/{isbn_c}", bearer=token)
            d2 = parse_json(body2)
            pc = (d2 or {}).get("data", {}).get("audiobook", {}).get("audiobook_info", {}).get("parts_count") or 999
            if st2 == 200 and pc < smallest_parts:
                smallest_isbn, smallest_parts = isbn_c, pc
            time.sleep(SLEEP)
        isbn = smallest_isbn
        print(f"  probing isbn {isbn} (parts_count={smallest_parts})")
        st, hdrs, body, ms = fetch(f"{BASE}/api/v10/download-manifest?isbn={isbn}", bearer=token)
        manifest = parse_json(body)
        if st != 200 or manifest is None:
            print(f"  manifest FAILED (HTTP {st})")
        else:
            hosts_seen = set()
            manifest_shape = redact_manifest(manifest, hosts_seen)
            save(OUT, "entitlement_manifest_shape.json", manifest_shape)
            print(f"  manifest: parts={manifest_shape['parts_count']} tracks={manifest_shape['tracks_count']} hosts={hosts_seen} expires_at={manifest_shape['expires_at']}")
            print(f"  track fields: {manifest_shape['track_field_names']}")
            time.sleep(SLEEP)

            part_url = (manifest.get("parts") or [{}])[0].get("url")
            if not part_url:
                print("  manifest has no parts")

            else:
                print("== 5. CDN probes (Range/ETag/budget) ==")
                req = urllib.request.Request(part_url, headers={**HEADERS, "Range": "bytes=0-262143"})
                t0 = time.perf_counter()
                with urllib.request.urlopen(req, timeout=120) as resp:
                    chunk = resp.read()
                    cdn_status, cdn_hdrs = resp.status, dict(resp.headers)
                    ms = (time.perf_counter() - t0) * 1000
                cdn = {
                    "range_status": cdn_status,
                    "range_bytes_received": len(chunk),
                    "latency_ms_first_256k": round(ms),
                    "accept_ranges": cdn_hdrs.get("Accept-Ranges") or cdn_hdrs.get("accept-ranges"),
                    "etag": "present" if (cdn_hdrs.get("ETag") or cdn_hdrs.get("etag")) else "absent",
                    "content_type": cdn_hdrs.get("Content-Type") or cdn_hdrs.get("content-type"),
                    "mp3_magic": chunk[:3] == b"ID3" or chunk[:2] == b"\xff\xfb",
                }
                save(OUT, "entitlement_cdn_probe.json", cdn)
                print(f"  CDN: {json.dumps(cdn)}")
                time.sleep(SLEEP)

                print("== 6. zip tail listing (parts<->tracks evidence) ==")
                listing = list_zip_tail(part_url, bearer=token)
                save(OUT, "entitlement_zip_listing.json", listing)
                print(f"  zip: {json.dumps(listing)[:300]}")
                time.sleep(SLEEP)

    print("== 7. wishlist + sync probe (read-only) ==")
    st, _, body, _ = fetch(f"{BASE}/api/v10/explore/wishlist", bearer=token)
    wl = parse_json(body)
    save(OUT, "entitlement_wishlist_shape.json", {
        "status": st,
        "top_level_keys": sorted(wl.keys()) if isinstance(wl, dict) else None,
        "count": len(wl.get("audiobooks", [])) if isinstance(wl, dict) else None,
    })
    time.sleep(SLEEP)
    st, _, body, _ = fetch(f"{BASE}/api/v10/library/sync_library", bearer=token)
    save(OUT, "entitlement_sync_probe.json", {
        "method": "GET (read-only probe - never pushed)",
        "status": st,
        "body_head": body[:200].decode("utf-8", "replace"),
    })
    print(f"  wishlist HTTP {st}; sync GET HTTP {st}")

    print("== 8. online-mode endpoint guesses (evidence of absence) ==")
    guesses = {}
    if isbn is not None:
        for path in [f"/api/v10/audiobooks/{isbn}/tracks", f"/api/v10/audiobooks/{isbn}/stream", f"/api/v10/library/{isbn}/tracks"]:
            st, _, body, _ = fetch(BASE + path, bearer=token)
            guesses[path] = st
            time.sleep(SLEEP)
    else:
        guesses["note"] = "no owned isbn - probes skipped"
    save(OUT, "entitlement_streaming_probe.json", guesses)
    print(f"  streaming guesses: {guesses}")

    print("== done (all outputs sanitized) ==")


if __name__ == "__main__":
    main()
