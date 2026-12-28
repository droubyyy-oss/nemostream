"""A small IPTV server for the emulator test: Xtream Codes and a Stalker portal, with one movie, one series and two channels.
Usage: fake_tv.py PORT MOVIE_FILE [CONFIG_JSON]"""
import json
import os
import re
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

MOVIE = open(sys.argv[2], "rb").read()
CONFIG = open(sys.argv[3], "rb").read() if len(sys.argv) > 3 else b"{}"
MAC = "00:1A:79:12:34:56"
HOST = "http://10.0.2.2:" + sys.argv[1]


def xtream(q):
    if q.get("username") != "user" or q.get("password") != "pass":
        return {"user_info": {"auth": 0}}
    vod = {"stream_id": 1, "name": "Test Movie", "category_id": "1", "container_extension": "mkv", "stream_icon": ""}
    return {
        None: {"user_info": {"auth": 1, "status": "Active", "exp_date": "1893456000"}},
        "get_live_categories": [{"category_id": "1", "category_name": "News"}],
        "get_live_streams": [{"stream_id": 7, "name": "Test Channel", "category_id": "1", "stream_icon": ""}],
        "get_vod_categories": [{"category_id": "1", "category_name": "Films"}],
        "get_vod_streams": [vod],
        "get_vod_info": {"info": {"plot": "A test"}},
        "get_series_categories": [{"category_id": "1", "category_name": "Shows"}],
        "get_series": [{"series_id": 3, "name": "Test Series", "category_id": "1", "cover": ""}],
        "get_series_info": {"info": {}, "episodes": {"1": [{"id": str(n), "episode_num": n, "season": 1, "container_extension": "mkv"} for n in (1, 2)]}},
    }.get(q.get("action"), [])


def stalker(q, headers):
    kind, action = q.get("type"), q.get("action")
    if action == "handshake":
        return {"token": "T0K3N"}
    if headers.get("Authorization") != "Bearer T0K3N" or "mac=" + MAC.replace(":", "%3A") not in headers.get("Cookie", ""):
        return None
    if action == "get_genres":
        return [{"id": "*", "title": "All"}, {"id": "5", "title": "Sport"}]
    if action == "get_all_channels":
        return {"data": [{"id": str(n), "name": f"Portal Channel {n}", "cmd": f"ffmpeg http://localhost/ch/{n}_", "tv_genre_id": "5", "logo": ""} for n in (1, 2)]}
    if action == "get_categories":
        return [{"id": "*", "title": "All"}, {"id": "9", "title": "Portal " + kind}]
    if action == "get_ordered_list":
        if "movie_id" in q:
            return {"data": [{"id": "4:1", "name": "Season 1", "cmd": "c2Vhc29u", "series": [1, 2]}]}
        if q.get("p") != "1":
            return {"data": []}
        return {"data": [{"id": "4", "name": "Portal " + ("Movie" if kind == "vod" else "Show"), "cmd": "bW92aWU=", "description": "", "screenshot_uri": ""}]}
    if action == "create_link":
        return {"cmd": f"ffmpeg {HOST}/movie/user/pass/1.mkv?made-for={kind}"}
    return {}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        url = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(url.query, keep_blank_values=True).items()}
        if url.path == "/player_api.php":
            self.send(json.dumps(xtream(q)).encode())
        elif url.path == "/portal.php":
            js = stalker(q, self.headers)
            self.send(b"Authorization failed." if js is None else json.dumps({"js": js}).encode())
        elif url.path == "/app.json":
            self.send(CONFIG)
        elif url.path.endswith(".mkv") or url.path.startswith("/live/"):
            m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            a = int(m[1]) if m else 0
            b = int(m[2]) if m and m[2] else len(MOVIE) - 1
            self.send(MOVIE[a:b + 1], "video/x-matroska", 206 if m else 200, {"Accept-Ranges": "bytes", "Content-Range": f"bytes {a}-{b}/{len(MOVIE)}"} if m else {})
        else:
            self.send(b"", code=404)

    def send(self, body, kind="application/json", code=200, more={}):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in more.items():
            self.send_header(k, v)
        self.end_headers()
        try:
            self.wfile.write(body)
        except OSError:
            pass


ThreadingHTTPServer(("0.0.0.0", int(sys.argv[1])), Handler).serve_forever()
