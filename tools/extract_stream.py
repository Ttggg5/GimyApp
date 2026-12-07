#!/usr/bin/env python3
"""Resolve a gmtv.app play page (/watch/<code>) into playable HLS URLs.

Pure HTTP, Python standard library only, so the logic maps 1:1 onto Kotlin
(OkHttp + Jsoup). No browser, no site JavaScript is executed.

Flow (see docs/stream-research.md):
  1. GET  https://gmtv.app/watch/<code>               -> HTML
       #player-frame[data-pk]  : 32-hex key for the episode
       #player-frame[data-ep]  : "<vod>-<sid>-<nid>"  (nid = episode index)
       .episodes-grid a        : every episode / version (a.active = this one)
       .updown a[data-step=next]: next episode
  2. GET  https://gmtv.app/api.php/pk/q?k=<pk>        -> {"c":200,"k":..,"l":[{"s":sid,"n":nid,"u":url}]}
       403 = key rejected (stale)  -> re-fetch the page once
       404 = episode not found
  3. per line: "u" is already an .m3u8 URL (mode "yt"), except "parse" lines
       (qsvip-*, JD-*, itdog-*, ...) which need
       GET https://v.attzy.com/ap/<mode>/api.php?url=<u>  -> {"code":200,"url":"https://...m3u8","type":"hls"}
  4. play with a User-Agent header (any non-empty UA works; no Referer/Origin/cookie needed).

Usage:
  python tools/extract_stream.py https://gmtv.app/watch/RPfNj5LuiNO
  python tools/extract_stream.py <url> --verify          # fetch playlist + first segment of every line
  python tools/extract_stream.py <url> --deep            # resolve every episode (1 page + 1 API call each)
  python tools/extract_stream.py <url> --verify --probe  # also run ffprobe (or PyAV) on the current line
"""
import argparse
import gzip
import json
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zlib
from html.parser import HTMLParser

SITE = "https://gmtv.app"
PLAYER_ORIGIN = "https://v.attzy.com"
DEFAULT_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

# Same rules as player-engine.js modeOf()
PARSE_HOSTS = ["iqiyi.com", "bilibili.com", "v.qq.com", "sohu.com", "pptv.com",
               "letv.com", "xigua.com", "mgtv.com", "v.youku.com"]


def mode_of(url):
    if "JD-" in url or "JDQM-" in url or "JDHG-" in url:
        return "jd"
    if "qsvip-" in url:
        return "qs"
    if "NS4K-" in url or "NSYS-" in url:
        return "ns"
    if "itdog-" in url:
        return "lb"
    if any(h in url for h in PARSE_HOSTS):
        return "lb"
    return "yt"


# --------------------------------------------------------------------------- HTTP

class Http:
    def __init__(self, ua, timeout=20, verbose=False):
        self.ua = ua
        self.timeout = timeout
        self.verbose = verbose
        self.count = 0

    def get(self, url, headers=None, byte_range=None):
        h = {"User-Agent": self.ua, "Accept-Encoding": "gzip, deflate"}
        if headers:
            h.update(headers)
        if byte_range:
            h["Range"] = "bytes=%d-%d" % byte_range
        req = urllib.request.Request(url, headers=h)
        t0 = time.time()
        for attempt in (1, 2):          # CDNs here drop connections now and then; retry once
            self.count += 1
            try:
                resp = urllib.request.urlopen(req, timeout=self.timeout)
                status, final, hdrs, body = resp.status, resp.geturl(), resp.headers, resp.read()
                break
            except urllib.error.HTTPError as e:
                status, final, hdrs, body = e.code, url, e.headers, e.read()
                break
            except (urllib.error.URLError, OSError) as e:
                if attempt == 2:
                    if self.verbose:
                        print("  [http] GET ERR %s %s" % (type(e).__name__, url[:140]), file=sys.stderr)
                    return 0, url, {}, b""
        enc = (hdrs.get("Content-Encoding") or "").lower()
        if enc == "gzip":
            body = gzip.decompress(body)
        elif enc == "deflate":
            body = zlib.decompress(body)
        if self.verbose:
            print("  [http] %s %d %.0fms %s" % ("GET", status, (time.time() - t0) * 1000, url[:140]), file=sys.stderr)
        return status, final, hdrs, body


# --------------------------------------------------------------------------- HTML

class WatchPageParser(HTMLParser):
    """Collects the handful of elements the player needs from /watch/<code>."""

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.player = {}
        self.title = ""
        self.episodes = []          # [{name, href, active}]
        self.next_href = ""
        self.prev_href = ""
        self._in_title_h1 = False
        self._in_title_a = False
        self._grid_depth = 0        # >0 while inside .episodes-grid
        self._cur_ep = None
        self._updown_a = None

    @staticmethod
    def _classes(attrs):
        return (attrs.get("class") or "").split()

    def handle_starttag(self, tag, attrs_list):
        a = dict(attrs_list)
        cls = self._classes(a)
        if a.get("id") == "player-frame":
            self.player = {k: v for k, v in a.items() if k.startswith("data-")}
        if tag == "h1" and "watch-title" in cls:
            self._in_title_h1 = True
        elif tag == "a" and self._in_title_h1:
            self._in_title_a = True
        if tag == "div" and "episodes-grid" in cls:
            self._grid_depth = 1
        elif tag == "div" and self._grid_depth:
            self._grid_depth += 1
        if tag == "a" and self._grid_depth:
            self._cur_ep = {"name": "", "href": a.get("href", ""), "active": "active" in cls}
        if tag == "a" and a.get("data-step") in ("next", "prev"):
            self._updown_a = a.get("data-step")
            if self._updown_a == "next":
                self.next_href = a.get("href", "")
            else:
                self.prev_href = a.get("href", "")

    def handle_endtag(self, tag):
        if tag == "a":
            if self._cur_ep is not None:
                self._cur_ep["name"] = self._cur_ep["name"].strip()
                self.episodes.append(self._cur_ep)
                self._cur_ep = None
            self._in_title_a = False
            self._updown_a = None
        if tag == "h1":
            self._in_title_h1 = False
        if tag == "div" and self._grid_depth:
            self._grid_depth -= 1

    def handle_data(self, data):
        if self._in_title_a:
            self.title += data
        if self._cur_ep is not None:
            self._cur_ep["name"] += data


def parse_watch_page(html, page_url):
    p = WatchPageParser()
    p.feed(html)
    ep = p.player.get("data-ep", "")
    m = re.match(r"^(\d+)-(\d+)-(\d+)$", ep)
    episodes = [{"name": e["name"], "page_url": urllib.parse.urljoin(page_url, e["href"]), "active": e["active"]}
                for e in p.episodes if e["href"]]
    current = next((e for e in episodes if e["active"]), None)
    return {
        "title": p.title.strip(),
        "pk": p.player.get("data-pk", ""),
        "ep": ep,
        "vod_id": int(m.group(1)) if m else None,
        "nid": int(m.group(3)) if m else None,
        "poster": p.player.get("data-pic", ""),
        "episodes": episodes,
        "episode": current["name"] if current else "",
        "next_page_url": urllib.parse.urljoin(page_url, p.next_href) if p.next_href else None,
        "prev_page_url": urllib.parse.urljoin(page_url, p.prev_href) if p.prev_href else None,
    }


# --------------------------------------------------------------------------- site API

class ExtractError(Exception):
    pass


def load_page(http, page_url, retry_stale=True):
    status, final, _, body = http.get(page_url)
    if status != 200:
        raise ExtractError("watch page HTTP %d" % status)
    page = parse_watch_page(body.decode("utf-8", "replace"), final)
    if not page["pk"]:
        raise ExtractError("no #player-frame[data-pk] on page (layout changed?)")
    api_url = SITE + "/api.php/pk/q?k=" + urllib.parse.quote(page["pk"])
    status, _, _, body = http.get(api_url, headers={"Referer": final, "Accept": "application/json"})
    if status == 403 and retry_stale:        # player-engine.js: 403 -> location.reload()
        return load_page(http, page_url, retry_stale=False)
    if status == 404:
        raise ExtractError("episode not found (API 404)")
    if status != 200:
        raise ExtractError("pk API HTTP %d" % status)
    data = json.loads(body.decode("utf-8"))
    if data.get("c") != 200 or not isinstance(data.get("l"), list):
        raise ExtractError("pk API returned %r" % data)
    page["page_url"] = final
    page["api"] = data
    return page


def resolve_line_url(http, raw_url, mode):
    """Returns (stream_url, note). Mirrors /pe/app.js resolve()."""
    if mode == "yt":
        return (raw_url, None) if re.match(r"^https?://", raw_url, re.I) else (None, "not a URL")
    if mode == "ns":
        return None, "mode ns (player.aigm.tv) not supported"
    url = "%s/ap/%s/api.php?url=%s" % (PLAYER_ORIGIN, mode, urllib.parse.quote(raw_url, safe=""))
    status, _, _, body = http.get(url, headers={"Accept": "application/json"})
    text = body.decode("utf-8", "replace")
    at = text.find("{")
    try:
        data = json.loads(text[at:] if at > 0 else text)
    except ValueError:
        return None, "resolver HTTP %d, not JSON" % status
    u = str(data.get("url") or "")
    if int(data.get("code") or 0) != 200 or not re.match(r"^https?://", u, re.I):
        return None, "resolver said %s" % (data.get("msg") or data.get("code"))
    if re.search(r"//api\.huaqi\.pro", u, re.I):
        return None, "resolver returned api.huaqi.pro (treated as failure by the site)"
    return u, None


def build_lines(http, page):
    lines = []
    for i, l in enumerate(page["api"]["l"]):
        raw = str(l.get("u") or "")
        mode = mode_of(raw)
        stream, note = resolve_line_url(http, raw, mode)
        item = {
            "name": "線路 %d" % (i + 1),         # the site shows no source names, only "線路 N" in API order
            "sid": l.get("s"),
            "nid": l.get("n"),
            "mode": mode,
            "raw_url": raw,
            "stream_url": stream,
        }
        if page["nid"] is not None and l.get("n") != page["nid"]:
            # Not an error: "n" is the line's own index. The API matches episodes by name, so a line that
            # skipped episodes reports a smaller n for the right episode (verified by upload date + duration).
            item["note"] = "line-internal episode index %s (page index %s)" % (l.get("n"), page["nid"])
        if note:
            item["note"] = note      # resolver failure overrides the index note
        lines.append(item)
    return lines


# --------------------------------------------------------------------------- verification

def _first_uri(text, base):
    for row in text.splitlines():
        row = row.strip()
        if row and not row.startswith("#"):
            return urllib.parse.urljoin(base, row)
    return ""


def _best_variant(text, base):
    best, best_bw, pending = "", -1, None
    for row in text.splitlines():
        row = row.strip()
        if row.startswith("#EXT-X-STREAM-INF"):
            m = re.search(r"BANDWIDTH=(\d+)", row)
            pending = int(m.group(1)) if m else 0
        elif row and not row.startswith("#") and pending is not None:
            if pending > best_bw:
                best, best_bw = urllib.parse.urljoin(base, row), pending
            pending = None
    return best


def verify_stream(http, url, headers):
    out = {"ok": False}
    status, final, hdrs, body = http.get(url, headers=headers)
    out["playlist_status"] = status
    text = body.decode("utf-8", "replace")
    if status != 200 or "#EXTM3U" not in text:
        out["error"] = "playlist not reachable / not HLS"
        return out
    out["playlist"] = "master" if "#EXT-X-STREAM-INF" in text else "media"
    media_url = final
    if out["playlist"] == "master":
        media_url = _best_variant(text, final)
        status, media_url, _, body = http.get(media_url, headers=headers)
        out["media_status"] = status
        text = body.decode("utf-8", "replace")
        if status != 200 or "#EXTM3U" not in text:
            out["error"] = "media playlist not reachable"
            return out
    out["media_url"] = media_url
    segs = [urllib.parse.urljoin(media_url, r.strip()) for r in text.splitlines()
            if r.strip() and not r.startswith("#")]
    out["segments"] = len(segs)
    out["duration_s"] = round(sum(float(x) for x in re.findall(r"#EXTINF:([\d.]+)", text)), 1)
    out["discontinuities"] = text.count("#EXT-X-DISCONTINUITY")
    out["segment_hosts"] = sorted({urllib.parse.urlsplit(s).netloc for s in segs})
    key = re.search(r"#EXT-X-KEY:METHOD=([A-Z0-9-]+)", text)
    out["encryption"] = key.group(1) if key else "NONE"
    if not segs:
        out["error"] = "no segments"
        return out
    status, _, hdrs, body = http.get(segs[0], headers=headers, byte_range=(0, 188 * 64 - 1))
    out["first_segment"] = segs[0]
    out["first_segment_status"] = status
    out["first_segment_type"] = hdrs.get("Content-Type", "")
    head = body[:8]
    if head[:1] == b"\x47":
        out["first_segment_format"] = "mpeg-ts"
    elif head[4:8] in (b"ftyp", b"styp", b"moof"):
        out["first_segment_format"] = "fmp4"
    else:
        out["first_segment_format"] = "unknown (%s)" % head.hex()
    out["ok"] = status in (200, 206) and not out["first_segment_format"].startswith("unknown")
    return out


# Some lines (qsvip -> aws.shenhua7.vip) use extension-less segment URLs ("/tg/22/BQAC...?verify=").
# FFmpeg >= 7.1 refuses those unless told not to be picky. ExoPlayer sniffs content and does not care.
FFMPEG_HLS_OPTS = {"allowed_extensions": "ALL", "extension_picky": "0"}


def probe_stream(url, ua):
    """ffprobe if on PATH, else PyAV if installed. Returns a dict or None."""
    exe = shutil.which("ffprobe")
    if exe:
        base = [exe, "-v", "error", "-user_agent", ua, "-show_entries",
                "stream=codec_type,codec_name,width,height:format=format_name,duration", "-of", "json"]
        extra = [x for k, v in FFMPEG_HLS_OPTS.items() for x in ("-" + k, v)]
        try:
            r = subprocess.run(base + extra + [url], capture_output=True, text=True, timeout=90)
            if r.returncode != 0:            # older ffprobe without -extension_picky
                r = subprocess.run(base + [url], capture_output=True, text=True, timeout=90)
            return {"tool": "ffprobe", **json.loads(r.stdout or "{}")}
        except Exception as e:  # noqa: BLE001
            return {"tool": "ffprobe", "error": str(e)}
    try:
        import av  # type: ignore
    except ImportError:
        return None
    try:
        c = av.open(url, options={"user_agent": ua, **FFMPEG_HLS_OPTS}, timeout=30)
        streams = []
        for s in c.streams:
            cc = s.codec_context
            streams.append({"type": s.type, "codec": cc.name if cc else None,
                            "width": getattr(cc, "width", None) if cc else None,
                            "height": getattr(cc, "height", None) if cc else None})
        res = {"tool": "PyAV/FFmpeg " + av.__version__, "format": c.format.name,
               "duration_s": round(c.duration / 1e6, 1) if c.duration else None, "streams": streams}
        c.close()
        return res
    except Exception as e:  # noqa: BLE001
        return {"tool": "PyAV", "error": str(e)}


# --------------------------------------------------------------------------- main

def extract(page_url, ua=DEFAULT_UA, verify=False, deep=False, probe=False, verbose=False):
    http = Http(ua, verbose=verbose)
    page = load_page(http, page_url)
    lines = build_lines(http, page)
    headers = {"User-Agent": ua}

    episodes = [{"name": e["name"], "page_url": e["page_url"]} for e in page["episodes"]]
    by_sid = {}
    if deep:
        for e in page["episodes"]:
            try:
                p = page if e["active"] else load_page(http, e["page_url"])
            except ExtractError:
                continue
            for l in p["api"]["l"]:
                by_sid.setdefault(l.get("s"), {})[e["page_url"]] = {"nid": l.get("n"), "raw_url": l.get("u")}
        # sids that only exist on other episodes (e.g. a movie's "英语"/"TC" versions live on other sids)
        known = {l["sid"] for l in lines}
        for sid in by_sid:
            if sid not in known:
                lines.append({"name": "sid %s" % sid, "sid": sid, "nid": None, "mode": None, "raw_url": None,
                              "stream_url": None, "note": "line not offered for this episode"})
    for line in lines:
        eps = []
        for e in episodes:
            item = dict(e)
            if deep:
                hit = by_sid.get(line["sid"], {}).get(e["page_url"])
                item["available"] = bool(hit)
                if hit:
                    item["nid"] = hit["nid"]
                    m = mode_of(hit["raw_url"])
                    item["stream_url"] = hit["raw_url"] if m == "yt" else None
                    if m != "yt":
                        item["mode"] = m      # resolve lazily: parse-mode URLs carry a short-lived signature
            eps.append(item)
        line["episodes"] = eps
        if verify and line.get("stream_url"):
            line["verify"] = verify_stream(http, line["stream_url"], headers)

    current = None
    for line in lines:            # site order: first line (player-engine.js `list[0]`), skipping unusable ones
        if not line.get("stream_url"):
            continue
        if verify and not line.get("verify", {}).get("ok"):
            continue
        current = line
        break
    out = {
        "title": page["title"],
        "episode": page["episode"],
        "page_url": page["page_url"],
        "vod_id": page["vod_id"],
        "episode_index": page["nid"],
        "poster": page["poster"] or None,
        "lines": lines,
        "current": None if current is None else {
            "line": current["name"],
            "sid": current["sid"],
            "stream_url": current["stream_url"],
            "headers": headers,
        },
        "next_page_url": page["next_page_url"],
        "prev_page_url": page["prev_page_url"],
        "http_requests": http.count,
    }
    if probe and current:
        out["current"]["probe"] = probe_stream(current["stream_url"], ua)
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("url", help="https://gmtv.app/watch/<code>")
    ap.add_argument("--ua", default=DEFAULT_UA, help="User-Agent to send (must be non-empty)")
    ap.add_argument("--verify", action="store_true", help="fetch playlist + first segment of every line")
    ap.add_argument("--probe", action="store_true", help="run ffprobe / PyAV on the chosen line")
    ap.add_argument("--deep", action="store_true", help="resolve every episode page (2 requests per episode)")
    ap.add_argument("-v", "--verbose", action="store_true", help="log HTTP requests to stderr")
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    try:
        res = extract(a.url, ua=a.ua, verify=a.verify, deep=a.deep, probe=a.probe, verbose=a.verbose)
    except ExtractError as e:
        print(json.dumps({"error": str(e)}, ensure_ascii=False))
        sys.exit(1)
    json.dump(res, sys.stdout, ensure_ascii=False, indent=2)
    print()


if __name__ == "__main__":
    main()
