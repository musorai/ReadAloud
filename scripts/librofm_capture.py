#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""libro.fm L0 anonymous fixture capture (LIBROFM_IMPLEMENTATION_PLAN.md L0).

Captures the anonymous API surface into app/src/test/fixtures/librofm/ and
runs the corpus sweeps + pagination probe + rate budgets. Polite: ~1 request
per second, sequential. Entitlement captures (L0.4) are NOT here - they need
a real account and are captured separately, sanitised, by hand.

Usage: python3 scripts/librofm_capture.py [--out app/src/test/fixtures/librofm]
"""

import json
import os
import sys
import time
import urllib.request
import urllib.error

BASE = "https://libro.fm"
HEADERS = {
    "User-Agent": "okhttp/4.12.0",
    "X-LibroFm-AppVer": "7.38.2",
    "X-LibroFm-Device": "Pixel 8",
    "X-LibroFm-OsVer": "Android 34",
}
OUT_DEFAULT = os.path.join(os.path.dirname(__file__), "..", "app/src/test/fixtures/librofm")
SLEEP = 1.0  # seconds between requests (the polite budget)


def fetch(path_or_url, binary=False, timeout=30):
    url = path_or_url if path_or_url.startswith("http") else BASE + path_or_url
    req = urllib.request.Request(url, headers=HEADERS)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = resp.read()
            ms = (time.perf_counter() - t0) * 1000
            return resp.status, dict(resp.headers), body, ms, None
    except urllib.error.HTTPError as e:
        body = e.read()
        ms = (time.perf_counter() - t0) * 1000
        return e.code, dict(e.headers), body, ms, None
    except Exception as e:  # network error
        return None, None, b"", 0.0, str(e)


def save(out, name, data):
    with open(os.path.join(out, name), "w") as f:
        if isinstance(data, (dict, list)):
            json.dump(data, f, indent=1, ensure_ascii=False)
        else:
            f.write(data)
    print(f"  saved {name}")


def save_json(out, name, status, headers, body):
    try:
        parsed = json.loads(body.decode("utf-8"))
    except Exception:
        save(out, name + ".txt", f"HTTP {status}\n\n{body[:2000].decode('utf-8', 'replace')}")
        return parsed if False else None
    save(out, name, parsed)
    return parsed


def main():
    out = os.path.abspath(sys.argv[sys.argv.index("--out") + 1]) if "--out" in sys.argv else os.path.abspath(OUT_DEFAULT)
    os.makedirs(out, exist_ok=True)
    budgets = {}
    sweep = []

    print("== 1. search captures ==")
    # First/middle/last page for one query, an empty query, an out-of-range page.
    status, headers, body, ms, err = fetch("/api/v10/explore/search?q=dune&page=1")
    d1 = save_json(out, "search_dune_p1.json", status, headers, body)
    budgets["search_cold_ms"] = round(ms)
    time.sleep(SLEEP)
    total_pages = d1["audiobook_collection"]["total_pages"] if d1 else None
    print(f"  dune total_pages={total_pages}")

    if total_pages and total_pages >= 2:
        _, _, body, ms, _ = fetch(f"/api/v10/explore/search?q=dune&page=2")
        save_json(out, "search_dune_p2.json", status, headers, body)
        time.sleep(SLEEP)
        _, _, body, ms, _ = fetch(f"/api/v10/explore/search?q=dune&page={total_pages}")
        save_json(out, "search_dune_last.json", status, headers, body)
        time.sleep(SLEEP)

    _, _, body, ms, _ = fetch("/api/v10/explore/search?q=zzxqjqpzzz&page=1")
    save_json(out, "search_empty.json", status, headers, body)
    time.sleep(SLEEP)

    oor_page = (total_pages or 1) + 5
    status_oor, _, body, ms, _ = fetch(f"/api/v10/explore/search?q=dune&page={oor_page}")
    save_json(out, "search_out_of_range.json", status_oor, headers, body)
    oor_count = len(json.loads(body).get("audiobook_collection", {}).get("audiobooks", [])) if status_oor == 200 else None
    time.sleep(SLEEP)

    # Exact-10 full page: a broad query.
    status_f, _, body, ms, _ = fetch("/api/v10/explore/search?q=love&page=1")
    love = json.loads(body)
    save_json(out, "search_full_page.json", status_f, headers, body)
    full_count = len(love["audiobook_collection"]["audiobooks"])
    time.sleep(SLEEP)

    # page=0 probe: 1-based contract check.
    status_0, _, body, ms, _ = fetch("/api/v10/explore/search?q=dune&page=0")
    p0 = json.loads(body) if status_0 == 200 else None
    p0_count = len(p0["audiobook_collection"]["audiobooks"]) if p0 else None
    p0_same_as_p1 = None
    if p0 and d1:
        p0_same_as_p1 = [b["isbn"] for b in p0["audiobook_collection"]["audiobooks"]] == \
                        [b["isbn"] for b in d1["audiobook_collection"]["audiobooks"]]
    time.sleep(SLEEP)

    pagination = {
        "dune_total_pages": total_pages,
        "page0_status": status_0,
        "page0_count": p0_count,
        "page0_same_isbn_list_as_page1": p0_same_as_p1,
        "out_of_range_page": oor_page,
        "out_of_range_status": status_oor,
        "out_of_range_count": oor_count,
        "full_page_query_love_count": full_count,
        "observed_page_size": 10,
        "verdict": "PIN IN README: 1-based iff page0_status!=200 or page0_count is empty/error",
    }
    save(out, "pagination_probe.json", pagination)
    print(f"  page0 status={status_0} count={p0_count} same_as_p1={p0_same_as_p1}; out_of_range status={status_oor} count={oor_count}")

    print("== 2. known details variants ==")
    known = [
        ("details_dune_5reviews.json", "9781427201447"),
        ("details_0reviews.json", "9781427202376"),
        ("details_1review.json", "9781666615050"),
    ]
    for name, isbn in known:
        _, _, body, ms, _ = fetch(f"/api/v10/explore/audiobook_details/{isbn}")
        save_json(out, name, 200, headers, body)
        time.sleep(SLEEP)

    print("== 3. corpus sweep (30 books) ==")
    queries = ["the", "love", "star", "dark", "sea"]
    isbns, seen = [], set()
    for q in queries:
        _, _, body, _, _ = fetch(f"/api/v10/explore/search?q={q}&page=1")
        time.sleep(SLEEP)
        try:
            books = json.loads(body)["audiobook_collection"]["audiobooks"]
        except Exception:
            continue
        for b in books:
            i = b["isbn"]
            if i not in seen:
                seen.add(i)
                isbns.append((i, b["title"]))
        if len(isbns) >= 36:
            break
    isbns = isbns[:30]

    stability_before = {}
    for i, (isbn, title) in enumerate(isbns):
        st, _, body, ms, _ = fetch(f"/api/v10/explore/audiobook_details/{isbn}")
        if st != 200:
            sweep.append({"isbn": isbn, "title": title, "status": st})
            continue
        d = json.loads(body)
        a = d["data"]["audiobook"]
        rec = {
            "isbn": isbn,
            "title": title,
            "status": st,
            "sample_url_present": bool(d["data"].get("sample_url")),
            "requires_drm": d["data"]["purchase_info"].get("requires_drm"),
            "for_sale": d["data"]["purchase_info"].get("for_sale"),
            "owned": d["data"]["purchase_info"].get("owned"),
            "price": d["data"]["purchase_info"].get("price"),
            "audio_language": a["audiobook_info"].get("audio_language"),
            "ai_narrated": a["audiobook_info"].get("ai_narrated"),
            "track_count": a["audiobook_info"].get("track_count"),
            "parts_count": a["audiobook_info"].get("parts_count"),
            "duration_sec": a["audiobook_info"].get("duration"),
            "reviews_count": len(a.get("recommendations", [])),
            "tracks_updated_at": a["audiobook_info"].get("tracks_updated_at"),
            "series": a.get("series"),
            "created_at": a.get("created_at"),
            "latency_ms": round(ms),
        }
        sweep.append(rec)
        if i < 5:
            stability_before[isbn] = a["audiobook_info"].get("tracks_updated_at")
        # live examples for fixtures we still need
        if not any(k.startswith("details_ai_narrated") for k in os.listdir(out)) and rec["ai_narrated"] is True:
            save_json(out, "details_ai_narrated.json", st, headers, body)
        if not any(k.startswith("details_no_sample") for k in os.listdir(out)) and not rec["sample_url_present"]:
            save_json(out, "details_no_sample.json", st, headers, body)
        if not any(k.startswith("details_for_sale_false") for k in os.listdir(out)) and rec["for_sale"] is False:
            save_json(out, "details_for_sale_false.json", st, headers, body)
        time.sleep(SLEEP)

    # tracks_updated_at stability: re-fetch the first 5.
    stability = []
    for isbn, before in stability_before.items():
        st, _, body, _, _ = fetch(f"/api/v10/explore/audiobook_details/{isbn}")
        after = json.loads(body)["data"]["audiobook"]["audiobook_info"].get("tracks_updated_at") if st == 200 else None
        stability.append({"isbn": isbn, "before": before, "after": after, "stable": before == after})
        time.sleep(SLEEP)

    # totals for the README decision
    n = len(sweep)
    with_sample = sum(1 for r in sweep if r.get("sample_url_present"))
    with_drm = sum(1 for r in sweep if r.get("requires_drm") is True)
    langs = sorted({r.get("audio_language") for r in sweep if r.get("audio_language")})
    corpus = {
        "books": sweep,
        "totals": {
            "count": n,
            "sample_url_present": with_sample,
            "sample_url_absent": n - with_sample,
            "requires_drm_true": with_drm,
            "ai_narrated_true": sum(1 for r in sweep if r.get("ai_narrated") is True),
            "audio_languages": langs,
        },
        "tracks_updated_at_stability": stability,
    }
    save(out, "corpus_study.json", corpus)
    print(f"  corpus: {n} books, sample present {with_sample}/{n}, drm_true {with_drm}, languages={langs}")

    print("== 4. playlist / covers / sample / deep-link / bot-gate ==")
    _, _, body, _, _ = fetch("/api/v10/explore/playlists/1309")
    save_json(out, "playlist_1309_full_cast.json", 200, headers, body)
    time.sleep(SLEEP)

    st, hdrs, body, _, _ = fetch("https://covers.libro.fm/9781427201447_1120.jpg")
    head = f"HTTP {st}\n" + "\n".join(f"{k}: {v}" for k, v in hdrs.items() if k.lower() in
        ("content-type", "content-length", "accept-ranges", "server", "x-cache", "cache-control"))
    save(out, "cover_headers.txt", head)
    time.sleep(SLEEP)

    req = urllib.request.Request("https://samples.libro.fm/9781427201447_sample.m4a",
                                 headers={**HEADERS, "Range": "bytes=0-1023"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        hdrs = dict(resp.headers)
        sample_status = resp.status
    head = f"HTTP {sample_status} (Range: bytes=0-1023)\n" + "\n".join(f"{k}: {v}" for k, v in hdrs.items() if k.lower() in
        ("content-type", "content-length", "content-range", "accept-ranges", "server", "x-cache", "etag", "last-modified"))
    save(out, "sample_range_headers.txt", head)
    time.sleep(SLEEP)

    deeplink = {}
    for label, url in [("bare_isbn", "https://libro.fm/audiobooks/9781427201447"),
                       ("slug", "https://libro.fm/audiobooks/9781427201447-dune")]:
        st, hdrs, _, _, _ = fetch(url)
        deeplink[label] = {"url": url, "status": st,
                           "location": hdrs.get("Location") or hdrs.get("location")}
        time.sleep(SLEEP)
    save(out, "deeplink_probe.json", deeplink)

    # bot gate: homepage with the app UA (expected 403 + challenge page)
    st, hdrs, body, _, _ = fetch("/")
    head = f"HTTP {st}\n" + "\n".join(f"{k}: {v}" for k, v in hdrs.items() if k.lower() in
        ("content-type", "server", "x-cache")) + "\n\n--- body head (2 KiB) ---\n" + \
        body[:2048].decode("utf-8", "replace")
    save(out, "botgate_homepage_403.txt", head)

    print("== 5. budgets ==")
    # warm search (cache-warm on our side means nothing to them; measure anyway)
    _, _, body, ms, _ = fetch("/api/v10/explore/search?q=dune&page=1")
    budgets["search_warm_ms"] = round(ms)
    t0 = time.perf_counter()
    fetch(f"/api/v10/explore/audiobook_details/9781427201447")
    budgets["details_ms"] = round((time.perf_counter() - t0) * 1000)
    time.sleep(SLEEP)
    t0 = time.perf_counter()
    fetch("/api/v10/download-manifest?isbn=9781427201447")  # 401 anonymous - roundtrip shape
    budgets["manifest_anon_401_ms"] = round((time.perf_counter() - t0) * 1000)
    budgets["note"] = "latency_ms per corpus book in corpus_study.json; download-job budget pending L0.4 (account)"
    save(out, "budgets.json", budgets)
    print(f"  budgets: {budgets}")

    print("== done ==")
    print(f"fixtures in {out}")


if __name__ == "__main__":
    main()
