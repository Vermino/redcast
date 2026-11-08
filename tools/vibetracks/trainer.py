"""Desktop train mode: press out toy tracks for RedGIFs clips in the browser,
the same tracks the phone's train mode records, to go through a lot of clips
quickly with a mouse and keyboard.

    python tools/vibetracks/trainer.py            (opens http://127.0.0.1:8765)
    python tools/vibetracks/trainer.py --data <dir> --port 8765 --no-open

Only the Python standard library is needed. Clips come from RedGIFs: by
default the ones with prepared tracks (app/src/main/assets/vibetracks.json),
so the motion reader's track shows beside yours, then Trending or tags you
pick in the page. Videos are fetched through this server and kept in
<data>/clips (the oldest are dropped past --keep-clips).

What it writes, in <data> (default ~/redcast-training):

- trained.json: {clip id: {"creator", "levels", "speeds", "updated"}}, the
  latest track per clip. "levels" is the phone's format: one character per
  50 ms, 0-9, or '.' where nothing was pressed out yet. "speeds" is the same
  length and says how fast the clip was playing when each step was last
  written: 'q' quarter, 'h' half, 'f' full, '.' none.
- takes.jsonl: one line per finished take (leaving a clip, Redo, or saving it
  again after a change), so a clip pressed out twice keeps both, to measure
  how far behind the clip the hand runs.
"""

import argparse
import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from concurrent.futures import ThreadPoolExecutor
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

API = "https://api.redgifs.com"
USER_AGENT = "Redcast/1.0 (Android)"
HERE = os.path.dirname(os.path.abspath(__file__))
PAGE = os.path.join(HERE, "trainer.html")
PREPARED = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "vibetracks.json")
ID_CHARS = set("abcdefghijklmnopqrstuvwxyz0123456789")


class RedGifs:
    """Clip metadata from the RedGIFs API with a temporary token, kept for the session."""

    def __init__(self):
        self.token = None
        self.gifs = {}
        self.lock = threading.Lock()

    def _get(self, path, retry=True):
        if not self.token:
            self.token = self._fetch(f"{API}/v2/auth/temporary", None)["token"]
        try:
            return self._fetch(API + path, self.token)
        except urllib.error.HTTPError as error:
            if error.code == 401 and retry:
                self.token = None
                return self._get(path, retry=False)
            raise

    @staticmethod
    def _fetch(url, token):
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        if token:
            request.add_header("Authorization", f"Bearer {token}")
        with urllib.request.urlopen(request, timeout=30) as response:
            return json.load(response)

    def _keep(self, batch):
        out = []
        for gif in batch:
            urls = gif.get("urls") or {}
            if gif.get("type") != 1 or not (urls.get("hd") or urls.get("sd")):
                continue
            with self.lock:
                self.gifs[gif["id"]] = gif
            out.append(gif["id"])
        return out

    def gif(self, id_):
        with self.lock:
            known = self.gifs.get(id_)
        if known:
            return known
        gif = self._get(f"/v2/gifs/{id_}").get("gif")
        if not gif:
            raise KeyError(id_)
        self._keep([gif])
        return gif

    def trending(self, page):
        return self._keep(self._get(f"/v2/feeds/trending/popular?count=40&page={page}").get("gifs", []))

    def search(self, tags, page):
        query = urllib.parse.urlencode({"tags": tags, "order": "trending", "count": 40, "page": page})
        return self._keep(self._get(f"/v2/gifs/search?{query}").get("gifs", []))


class Store:
    """trained.json and takes.jsonl in the data folder."""

    def __init__(self, folder):
        self.folder = folder
        self.path = os.path.join(folder, "trained.json")
        self.takes = os.path.join(folder, "takes.jsonl")
        self.lock = threading.Lock()
        self.tracks = {}
        if os.path.exists(self.path):
            with open(self.path, encoding="utf-8") as f:
                self.tracks = json.load(f)

    def put(self, id_, creator, levels, speeds, take):
        with self.lock:
            if levels.strip("."):
                self.tracks[id_] = {"creator": creator, "levels": levels, "speeds": speeds, "updated": int(time.time())}
            else:
                self.tracks.pop(id_, None)
            temp = self.path + ".part"
            with open(temp, "w", encoding="utf-8") as f:
                json.dump(self.tracks, f, indent=1)
            os.replace(temp, self.path)
            if take and levels.strip("."):
                with open(self.takes, "a", encoding="utf-8") as f:
                    f.write(json.dumps({"id": id_, "creator": creator, "levels": levels, "speeds": speeds,
                                        "at": int(time.time())}) + "\n")


class Clips:
    """Video files fetched on demand and kept in a folder, oldest dropped past a limit."""

    def __init__(self, folder, redgifs, keep):
        self.folder = folder
        self.redgifs = redgifs
        self.keep = keep
        self.locks = {}
        self.lock = threading.Lock()
        os.makedirs(folder, exist_ok=True)

    def path(self, id_):
        path = os.path.join(self.folder, id_ + ".mp4")
        with self.lock:
            lock = self.locks.setdefault(id_, threading.Lock())
        with lock:
            if not os.path.exists(path):
                urls = self.redgifs.gif(id_)["urls"]
                request = urllib.request.Request(urls.get("hd") or urls["sd"], headers={"User-Agent": USER_AGENT})
                with urllib.request.urlopen(request, timeout=120) as response, open(path + ".part", "wb") as out:
                    while chunk := response.read(1 << 16):
                        out.write(chunk)
                os.replace(path + ".part", path)
                self._prune(path)
        os.utime(path)
        return path

    def prefetch(self, id_):
        threading.Thread(target=lambda: self._quiet(id_), daemon=True).start()

    def _quiet(self, id_):
        try:
            self.path(id_)
        except Exception:
            pass

    def _prune(self, fresh):
        files = [os.path.join(self.folder, f) for f in os.listdir(self.folder) if f.endswith(".mp4")]
        files.sort(key=os.path.getmtime)
        for old in files[:-self.keep]:
            if old != fresh:
                try:
                    os.remove(old)
                except OSError:
                    pass


def prepared_tracks():
    try:
        with open(PREPARED, encoding="utf-8") as f:
            return json.load(f).get("tracks", {})
    except OSError:
        return {}


def summary(gif, prepared, store):
    id_ = gif["id"]
    return {
        "id": id_,
        "creator": gif.get("userName") or "",
        "duration": float(gif.get("duration") or 0),
        "tags": gif.get("tags") or [],
        "width": gif.get("width"),
        "height": gif.get("height"),
        "prepared": (prepared.get(id_) or {}).get("levels"),
        "trained": store.tracks.get(id_),
    }


def make_handler(redgifs, store, clips, prepared):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _json(self, body, status=HTTPStatus.OK):
            data = json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def _fail(self, error):
            self._json({"error": f"{type(error).__name__}: {error}"}, HTTPStatus.BAD_GATEWAY)

        def do_GET(self):
            url = urllib.parse.urlparse(self.path)
            query = urllib.parse.parse_qs(url.query)
            try:
                if url.path == "/":
                    with open(PAGE, "rb") as f:
                        data = f.read()
                    self.send_response(HTTPStatus.OK)
                    self.send_header("Content-Type", "text/html; charset=utf-8")
                    self.send_header("Content-Length", str(len(data)))
                    self.send_header("Cache-Control", "no-store")
                    self.end_headers()
                    self.wfile.write(data)
                elif url.path == "/api/queue":
                    self._queue(query)
                elif url.path.startswith("/api/clip/"):
                    id_ = self._id(url.path[len("/api/clip/"):])
                    self._json(summary(redgifs.gif(id_), prepared, store))
                elif url.path.startswith("/api/prefetch/"):
                    clips.prefetch(self._id(url.path[len("/api/prefetch/"):]))
                    self._json({"ok": True})
                elif url.path.startswith("/video/"):
                    self._video(self._id(url.path[len("/video/"):]))
                else:
                    self.send_error(HTTPStatus.NOT_FOUND)
            except (ConnectionError, BrokenPipeError):
                pass
            except ValueError:
                self.send_error(HTTPStatus.BAD_REQUEST)
            except Exception as error:  # a failed clip or API call shows in the page, not here
                self._fail(error)

        def do_POST(self):
            try:
                if self.path != "/api/track":
                    return self.send_error(HTTPStatus.NOT_FOUND)
                length = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(min(length, 1 << 20)))
                id_ = self._id(body["id"])
                levels, speeds = str(body["levels"]), str(body.get("speeds") or "")
                if not set(levels) <= set("0123456789.") or not set(speeds) <= set("qhf."):
                    raise ValueError("bad track")
                store.put(id_, str(body.get("creator") or ""), levels, speeds, bool(body.get("take")))
                self._json({"ok": True, "trained": store.tracks.get(id_), "count": len(store.tracks)})
            except (ValueError, KeyError):
                self.send_error(HTTPStatus.BAD_REQUEST)

        @staticmethod
        def _id(text):
            if not text or not set(text) <= ID_CHARS:
                raise ValueError(text)
            return text

        def _queue(self, query):
            source = (query.get("source") or ["prepared"])[0]
            page = int((query.get("page") or ["1"])[0])
            if source == "prepared":
                gifs = self._many(list(prepared))
            elif source == "trending":
                gifs = [redgifs.gif(i) for i in redgifs.trending(page)]
            elif source == "tags":
                tags = (query.get("tags") or [""])[0].strip()
                if not tags:
                    raise ValueError("no tags")
                gifs = [redgifs.gif(i) for i in redgifs.search(tags, page)]
            elif source == "trained":
                gifs = self._many(list(store.tracks))
            else:
                raise ValueError(source)
            self._json({"clips": [summary(g, prepared, store) for g in gifs], "count": len(store.tracks)})

        @staticmethod
        def _many(ids):
            """Several clips' metadata at once; ones gone from RedGIFs are left out."""
            def one(id_):
                try:
                    return redgifs.gif(id_)
                except Exception:
                    return None
            with ThreadPoolExecutor(8) as pool:
                return [g for g in pool.map(one, ids) if g]

        def _video(self, id_):
            path = clips.path(id_)
            size = os.path.getsize(path)
            start, end = 0, size - 1
            ranged = self.headers.get("Range", "")
            if ranged.startswith("bytes="):
                first, _, last = ranged[6:].split(",")[0].partition("-")
                if first:
                    start = int(first)
                    end = min(int(last), size - 1) if last else size - 1
                elif last:
                    start = max(0, size - int(last))
                if start > end:
                    self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    self.send_header("Content-Range", f"bytes */{size}")
                    self.end_headers()
                    return
                self.send_response(HTTPStatus.PARTIAL_CONTENT)
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            else:
                self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            self.end_headers()
            with open(path, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(left, 1 << 16))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--data", default=os.path.join(os.path.expanduser("~"), "redcast-training"),
                        help="folder for trained.json, takes.jsonl and the clip cache")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--keep-clips", type=int, default=40, help="videos to keep in the cache")
    parser.add_argument("--no-open", action="store_true", help="don't open the browser")
    args = parser.parse_args()
    os.makedirs(args.data, exist_ok=True)

    redgifs = RedGifs()
    store = Store(args.data)
    clips = Clips(os.path.join(args.data, "clips"), redgifs, args.keep_clips)
    server = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(redgifs, store, clips, prepared_tracks()))
    url = f"http://127.0.0.1:{args.port}/"
    print(f"Trainer at {url}\nTracks go to {store.path} ({len(store.tracks)} so far). Ctrl+C to stop.", flush=True)
    if not args.no_open:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
