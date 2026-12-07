#!/usr/bin/env python3
"""Parse gmtv.app list pages (home, category, filter, ranking, search) into JSON.

Python standard library only, so the logic maps 1:1 onto Kotlin (OkHttp + Jsoup).
See docs/browse-research.md for the page structures and the Cloudflare rules.

Output:
  {"url", "status", "kind", "page", "last_page", "next_page_url", "max_known_page",
   "sections": [{"title", "more_url", "items": [{"title", "url", "poster", "badge", "meta", "rank"?}]}],
   "filters": [{"label", "options": [{"name", "url", "active"}]}]}
  On a Cloudflare challenge: {"url", "status": 403, "error": "cloudflare_challenge", ...}

Selectors (all pages share one card template):
  section       section.section  (ranking: section.top-col)   title h2 / more a.section__more
  card          article.card     (ranking: li.top-item)
  link          a.card__thumb[href]  ->  /watch/<code>
  poster        a.card__thumb img[src]  (no lazy-load attributes on this site)
  title         h3.card__title   (ranking: a.top-item__title)
  badge         span.card__badge (ranking: p.top-item__status)
  meta          p.card__meta     (cast on home/category; "<category> · <year>" on filter/search)
  pager         nav.pager: span.current, a[rel=next], a[rel=prev], numbered a
  filter rows   .filter-row: span.filter-label + .filter-options a(.active)

Usage:
  python tools/browse_extract.py https://gmtv.app/
  python tools/browse_extract.py https://gmtv.app/type/13-2.html
  python tools/browse_extract.py "https://gmtv.app/show/2-%E9%9F%93%E5%9C%8B----------.html"
  python tools/browse_extract.py https://gmtv.app/label/top.html
  python tools/browse_extract.py --search 兩京                      # needs a browser cf_clearance, see below
  python tools/browse_extract.py --file app/src/test/resources/gmtv/browse/home.html
  python tools/browse_extract.py URL --items-limit 3               # shorten the output

Search is behind a Cloudflare managed challenge (any request whose query has `wd=`).
Pass the cookie and the exact User-Agent of a browser that passed it; the cookie is read
from an environment variable so it never lands in shell history or files:
  set GMTV_COOKIE=cf_clearance=...      (PowerShell: $env:GMTV_COOKIE = "cf_clearance=...")
  python tools/browse_extract.py --search 兩京 --cookie-env GMTV_COOKIE --ua "<browser UA>"
"""
import argparse
import gzip
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
import zlib
from html.parser import HTMLParser

SITE = "https://gmtv.app"
# Android WebView UA with "; wv" removed - what the app sends.
DEFAULT_UA = ("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
SEARCH_PATH = "/search/-------------.html"


def search_url(keyword, page=1):
    q = urllib.parse.quote(keyword)
    if page <= 1:
        return "%s%s?wd=%s" % (SITE, SEARCH_PATH, q)
    return "%s/search/%s----------%d---.html" % (SITE, q, page)


# --------------------------------------------------------------------------- HTTP

def http_get(url, ua, cookie=None, timeout=20):
    h = {"User-Agent": ua, "Accept-Encoding": "gzip, deflate",
         "Accept-Language": "zh-TW,zh;q=0.9"}
    if cookie:
        h["Cookie"] = cookie
    req = urllib.request.Request(url, headers=h)
    try:
        resp = urllib.request.urlopen(req, timeout=timeout)
        status, final, hdrs, body = resp.status, resp.geturl(), resp.headers, resp.read()
    except urllib.error.HTTPError as e:
        status, final, hdrs, body = e.code, url, e.headers, e.read()
    enc = (hdrs.get("Content-Encoding") or "").lower()
    if enc == "gzip":
        body = gzip.decompress(body)
    elif enc == "deflate":
        body = zlib.decompress(body)
    return status, final, hdrs, body.decode("utf-8", "replace")


RATE_LIMIT_MARK = "請不要頻繁操作"   # site search interval page (served with HTTP 200)


def is_rate_limited(html):
    return RATE_LIMIT_MARK in html[:2000]


def is_challenge(status, hdrs, html):
    if hdrs is not None and (hdrs.get("cf-mitigated") or "").lower() == "challenge":
        return True
    return status in (403, 503) and ("<title>Just a moment" in html or "challenge-platform" in html)


# --------------------------------------------------------------------------- HTML

class ListPageParser(HTMLParser):
    """One pass over the page; collects sections/cards, pager and filter rows."""

    def __init__(self, base):
        super().__init__(convert_charrefs=True)
        self.base = base
        self.sections = []
        self.filters = []
        self.page_title = ""          # filter-bar__title / h1, for grids outside a <section>
        self.pager = {"current": None, "next": None, "prev": None, "numbers": [], "present": False}
        self._stack = []              # [(tag, role)] for every open element we care about
        self._section = None          # current section dict
        self._item = None             # current card dict
        self._text_target = None      # (dict, key) receiving text
        self._text_tag = None
        self._depth = 0
        self._filter = None
        self._in_filter_options = False
        self._filter_a = None
        self._in_pager = False
        self._pager_a = None
        self._pager_span = False
        self._in_bar_title = 0
        self._loose = None            # implicit section for grids outside <section>

    # -- helpers
    def _abs(self, href):
        return urllib.parse.urljoin(self.base, href) if href else ""

    def _target_section(self):
        if self._section is not None:
            return self._section
        if self._loose is None:
            self._loose = {"title": "", "more_url": None, "items": []}
            self.sections.append(self._loose)
        return self._loose

    # -- parser callbacks
    def handle_starttag(self, tag, attrs_list):
        a = dict(attrs_list)
        cls = (a.get("class") or "").split()
        self._depth += 1
        role = None

        if tag == "section" and ("section" in cls or "top-col" in cls):
            self._section = {"title": "", "more_url": None, "items": []}
            self.sections.append(self._section)
            role = "section"
        elif tag == "h2" and self._section is not None and not self._section["title"] and self._item is None:
            self._text_target, self._text_tag = (self._section, "title"), "h2"
        elif tag == "a" and "section__more" in cls and self._section is not None:
            self._section["more_url"] = self._abs(a.get("href"))
        elif (tag == "article" and ("card" in cls or "search-item" in cls)) or (tag == "li" and "top-item" in cls):
            self._item = {"title": "", "url": "", "poster": "", "badge": "", "meta": ""}
            self._target_section()["items"].append(self._item)
            role = "item"
        elif self._item is not None:
            if tag == "a" and ("card__thumb" in cls or "top-item__thumb" in cls or "search-item__thumb" in cls):
                self._item["url"] = self._abs(a.get("href"))
                if not self._item["title"]:
                    self._item["title"] = a.get("aria-label") or ""
            elif tag == "img" and not self._item["poster"]:
                src = a.get("data-src") or a.get("data-original") or a.get("src") or ""
                if not src and a.get("srcset"):
                    src = a["srcset"].split(",")[0].split()[0]
                self._item["poster"] = self._abs(src)
            elif (tag == "h3" and "card__title" in cls or tag == "a" and "top-item__title" in cls
                  or tag == "h2" and "search-item__title" in cls):
                self._item["title"] = ""
                self._text_target, self._text_tag = (self._item, "title"), tag
                if tag == "a" and not self._item["url"]:
                    self._item["url"] = self._abs(a.get("href"))
            elif "card__badge" in cls or "top-item__status" in cls:
                self._text_target, self._text_tag = (self._item, "badge"), tag
            elif "card__meta" in cls or "top-item__cast" in cls:
                self._text_target, self._text_tag = (self._item, "meta"), tag
            elif "search-item__meta" in cls and not self._item.get("_meta_done"):
                # first one: "<category> · <year> · <area> · <status>"; the second one is the cast
                self._item["_meta_done"] = True
                self._text_target, self._text_tag = (self._item, "meta"), tag
            elif "top-item__rank" in cls:
                self._item["rank"] = ""
                self._text_target, self._text_tag = (self._item, "rank"), tag

        # filter rows
        if tag == "div" and "filter-row" in cls:
            self._filter = {"label": "", "options": []}
            self.filters.append(self._filter)
        elif tag == "span" and "filter-label" in cls and self._filter is not None:
            self._text_target, self._text_tag = (self._filter, "label"), "span"
        elif tag == "div" and "filter-options" in cls:
            self._in_filter_options = True
        elif tag == "a" and self._in_filter_options and self._filter is not None:
            self._filter_a = {"name": "", "url": self._abs(a.get("href")), "active": "active" in cls}
            self._filter["options"].append(self._filter_a)
            self._text_target, self._text_tag = (self._filter_a, "name"), "a"
        if tag in ("h1", "h2") and "filter-bar__title" in cls:
            self._in_bar_title = self._depth
        elif tag == "h1" and "search-summary" in cls and not self.page_title:
            self._text_target, self._text_tag = (self, "page_title"), "h1"
        elif tag == "span" and self._in_bar_title and "sub" not in cls and not self.page_title:
            self._text_target, self._text_tag = (self, "page_title"), "span"

        # pager
        if tag == "nav" and "pager" in cls:
            self._in_pager = True
            self.pager["present"] = True
        elif self._in_pager and tag == "a":
            href = self._abs(a.get("href"))
            rel = a.get("rel")
            if rel == "next":
                self.pager["next"] = href
            elif rel == "prev":
                self.pager["prev"] = href
            else:
                self._pager_a = href
        elif self._in_pager and tag == "span" and "current" in cls:
            self._pager_span = True

        self._stack.append((tag, role))

    def handle_endtag(self, tag):
        # pop to the matching tag (tolerates unclosed <p>/<li>)
        idx = None
        for i in range(len(self._stack) - 1, -1, -1):
            if self._stack[i][0] == tag:
                idx = i
                break
        if idx is None:
            return
        closing = self._stack[idx:]
        del self._stack[idx:]
        self._depth = len(self._stack)
        for t, role in closing:
            if role == "item" and self._item is not None:
                if self._item.pop("_meta_done", None) and not self._item["badge"]:
                    self._item["badge"] = self._item["meta"].split(" · ")[-1].strip()
                self._item = None
            elif role == "section":
                self._section = None
        if self._text_target is not None and tag == self._text_tag:
            obj, key = self._text_target
            if isinstance(obj, dict):
                obj[key] = " ".join(obj[key].split())
            else:
                setattr(obj, key, " ".join(getattr(obj, key).split()))
            self._text_target = None
        if tag == "div" and self._in_filter_options:
            self._in_filter_options = False
            self._filter = None
        if tag in ("h1", "h2") and self._in_bar_title:
            self._in_bar_title = 0
        if tag == "a":
            self._filter_a = None
            self._pager_a = None
        if tag == "span":
            self._pager_span = False
        if tag == "nav" and self._in_pager:
            self._in_pager = False

    def handle_data(self, data):
        if self._text_target is not None:
            obj, key = self._text_target
            if isinstance(obj, dict):
                obj[key] = obj.get(key, "") + data
            else:
                setattr(obj, key, getattr(obj, key) + data)
        if self._in_pager and data.strip().isdigit():
            n = int(data.strip())
            if self._pager_span:
                self.pager["current"] = n
            if self._pager_a or self._pager_span:
                self.pager["numbers"].append(n)


def page_from_url(url):
    """Page number encoded in the URL (/type/13-2.html, /show/..-..-2---.html, /search/..)."""
    path = urllib.parse.urlparse(url).path
    m = re.match(r"^/type/\d+-(\d+)\.html$", path)
    if m:
        return int(m.group(1))
    m = re.match(r"^/(?:show|search)/([^/]*)\.html$", path)
    if m:
        parts = m.group(1).split("-")
        if len(parts) == 12 and parts[8].isdigit():      # /show/: id-area-by-class-lang-letter-level-order-PAGE-state-tag-year
            return int(parts[8])
        if len(parts) == 14 and parts[10].isdigit():     # /search/: wd-actor-area-by-class-director-lang-letter-level-order-PAGE-state-tag-year
            return int(parts[10])
    return 1


def kind_of(url):
    path = urllib.parse.urlparse(url).path
    if path in ("", "/"):
        return "home"
    for prefix, kind in (("/type/", "type"), ("/show/", "filter"), ("/label/", "ranking"),
                         ("/search", "search")):
        if path.startswith(prefix):
            return kind
    return "other"


def parse_list_page(html, url):
    p = ListPageParser(url)
    p.feed(html)
    p.close()
    for s in p.sections:
        if not s["title"]:
            s["title"] = p.page_title
    if not p.sections and p.page_title:      # empty filter / search result: keep the heading
        p.sections.append({"title": p.page_title, "more_url": None, "items": []})
    pg = p.pager
    page = pg["current"] or page_from_url(url)
    next_url = pg["next"]
    if not pg["present"]:
        last = page                   # no pager at all: single page
    elif next_url is None:
        # no "next" link: this is the last page - unless we are past the end
        # (an empty list with page links below the requested page)
        nums = pg["numbers"]
        last = page if pg["current"] is not None or not nums else max(nums)
    else:
        last = None                   # unknown: the pager never shows the total
    return {
        "url": url,
        "kind": kind_of(url),
        "page": page,
        "last_page": last,
        "next_page_url": next_url,
        "max_known_page": max(pg["numbers"] + [page]) if pg["present"] else page,
        "sections": [s for s in p.sections if s["items"] or s["title"]],
        "filters": [f for f in p.filters if f["options"]],
    }


# --------------------------------------------------------------------------- CLI

def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("url", nargs="?", help="gmtv.app page URL")
    ap.add_argument("--search", metavar="KEYWORD", help="build the search URL for KEYWORD")
    ap.add_argument("--page", type=int, default=1, help="page number for --search")
    ap.add_argument("--file", help="parse a saved HTML file instead of fetching")
    ap.add_argument("--base", default=None, help="URL the --file was saved from (for page/kind)")
    ap.add_argument("--ua", default=DEFAULT_UA, help="User-Agent (must match the browser for cf_clearance)")
    ap.add_argument("--cookie-env", metavar="VAR", help="read the Cookie header from this environment variable")
    ap.add_argument("--items-limit", type=int, default=0, help="keep only N items per section in the output")
    ap.add_argument("--no-filters", action="store_true", help="omit the filter rows")
    args = ap.parse_args()

    if args.file:
        with open(args.file, encoding="utf-8") as f:
            html = f.read()
        url = args.base or SITE + "/"
        status, hdrs = 200, None
        if "<title>Just a moment" in html:
            status = 403
    else:
        if args.search:
            url = search_url(args.search, args.page)
        elif args.url:
            url = args.url if args.url.startswith("http") else SITE + "/" + args.url.lstrip("/")
        else:
            ap.error("give a URL, --search or --file")
        cookie = os.environ.get(args.cookie_env) if args.cookie_env else None
        status, url, hdrs, html = http_get(url, args.ua, cookie)

    if is_challenge(status, hdrs, html):
        out = {"url": url, "kind": kind_of(url), "status": status, "error": "cloudflare_challenge",
               "sections": [], "page": None, "last_page": None, "next_page_url": None}
    elif is_rate_limited(html):
        out = {"url": url, "kind": kind_of(url), "status": status, "error": "search_rate_limited",
               "message": "search interval is 5 s (per PHPSESSID)",
               "sections": [], "page": None, "last_page": None, "next_page_url": None}
    else:
        out = parse_list_page(html, url)
        out["status"] = status
        if args.items_limit:
            for s in out["sections"]:
                n = len(s["items"])
                s["items"] = s["items"][:args.items_limit]
                s["item_count"] = n
        if args.no_filters:
            out.pop("filters", None)
    json.dump(out, sys.stdout, ensure_ascii=False, indent=1)
    sys.stdout.write("\n")
    return 0 if out.get("error") is None else 2


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
