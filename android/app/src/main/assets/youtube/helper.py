"""
Keeps yt-dlp loaded, so that not every link has to wait until Python and yt-dlp have started.

    python helper.py yt-dlp-folder [options for every question]

Each line that comes in is a question: the options for yt-dlp as a JSON list. The answer is a line with three numbers
(how it ended, how many bytes yt-dlp printed, how many bytes of messages it had) and then those bytes. The helper ends
when its input is closed.
"""
import gc
import io
import json
import os
import signal
import sys
import time
import traceback

program, *always = sys.argv[1:]
sys.path.insert(0, program)

# Only answers go out through the real output, whatever yt-dlp prints and whichever programs it starts.
questions, answers = os.fdopen(os.dup(0), 'rb'), os.fdopen(os.dup(1), 'wb')
nothing = os.open(os.devnull, os.O_RDWR)
os.dup2(nothing, 0)
os.dup2(nothing, 1)


def stop(*_):
    """Ends the program that solves the player's puzzle as well: it would go on alone for a long time."""
    os.killpg(os.getpgrp(), signal.SIGKILL)


try:
    os.setpgid(0, 0)
    signal.signal(signal.SIGTERM, stop)
except OSError:
    pass  # Then only the helper itself ends.

import yt_dlp

quick = 'visionos'


def keep_puzzle():
    """The solved player puzzle is good for all videos until YouTube has a new player, a few days later."""
    from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
    EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True


def keep_date():
    """With the player's date kept too, the player (3 MB) needn't be fetched for every video."""
    from yt_dlp.extractor.youtube import YoutubeIE
    load, store = YoutubeIE._load_player_data_from_cache, YoutubeIE._store_player_data_to_cache

    def loading(self, name, *a, **k):
        return load(self, name, *a, **({**k, 'use_disk_cache': True} if name == 'sts' else k))

    def storing(self, data, name, *a, **k):
        return store(self, data, name, *a, **({**k, 'use_disk_cache': True} if name == 'sts' else k))
    YoutubeIE._load_player_data_from_cache, YoutubeIE._store_player_data_to_cache = loading, storing


visitor = None  # who we are to YouTube, once it has asked
tries = 6


def come_back():
    """
    YouTube stops some connections and wants to know that nobody is a robot. That happens above all where many people
    share one address, as in mobile networks. Its answer has the id that every new visitor gets, and whoever comes back
    with that id is mostly let in, also for the next videos. It isn't kept: it goes when this helper ends.
    """
    from yt_dlp.extractor.youtube import YoutubeIE
    respond = YoutubeIE._extract_player_response

    def refused(r):
        status = (r.get('playabilityStatus') if isinstance(r, dict) else None) or {}
        return status.get('status') == 'LOGIN_REQUIRED' and 'not a bot' in str(status.get('reason')).replace('\u2019', "'")

    def responding(self, *a, **k):
        global visitor, tries
        asked = 0  # with this id
        for n in range(tries):
            if visitor:
                k['visitor_data'] = visitor
                asked += 1
            r = respond(self, *a, **k)
            if not refused(r):
                tries = 6
                return r
            # An id that isn't believed three times won't be later either.
            if not visitor or asked == 3:
                visitor, asked = (r.get('responseContext') or {}).get('visitorData'), 0
            if n < tries - 1:
                time.sleep(0.3 * (n + 1))
        # It really doesn't want to. The other ways that are tried now needn't insist as much.
        visitor, tries = None, 2
        return r
    YoutubeIE._extract_player_response = responding


def look_closer():
    """
    Without the video's web page yt-dlp doesn't say who made the video, though the player does. And Surge has no use
    for subtitles: working out the addresses of some hundred languages takes as long as all the rest.
    """
    from yt_dlp.extractor.youtube import YoutubeIE
    respond, extract = YoutubeIE._extract_player_response, YoutubeIE._real_extract

    def responding(self, *a, **k):
        r = respond(self, *a, **k)
        if isinstance(r, dict):
            r.pop('captions', None)
            self._surge_author = (r.get('videoDetails') or {}).get('author') or getattr(self, '_surge_author', None)
        return r

    def extracting(self, url):
        self._surge_author = None
        info = extract(self, url)
        if isinstance(info, dict) and not info.get('channel') and not info.get('uploader') and self._surge_author:
            info['uploader'] = self._surge_author
        return info
    YoutubeIE._extract_player_response, YoutubeIE._real_extract = responding, extracting


def know_quick():
    """The players yt-dlp uses where it can't solve puzzles. A newer yt-dlp may know better ones."""
    global quick
    from yt_dlp.extractor.youtube import YoutubeIE
    quick = ','.join(YoutubeIE._DEFAULT_JSLESS_CLIENTS) or quick


# yt-dlp works without these as well, and a newer one may look different inside.
for improve in (keep_puzzle, keep_date, come_back, look_closer, know_quick):
    try:
        improve()
    except Exception:
        traceback.print_exc()


def tidy(args):
    """Every new player leaves 5 MB behind: only the last two are of use."""
    try:
        folder = os.path.join(args[args.index('--cache-dir') + 1], 'challenge-solver')
        files = sorted((os.path.join(folder, f) for f in os.listdir(folder)), key=os.path.getmtime, reverse=True)
        for f in files[2:]:
            os.remove(f)
    except (ValueError, IndexError, OSError):
        pass


def answer(args):
    out, err = (io.TextIOWrapper(io.BytesIO(), 'utf-8', errors='replace', write_through=True) for _ in range(2))
    before = sys.stdout, sys.stderr
    sys.stdout, sys.stderr = out, err
    code = 0
    try:
        yt_dlp.main(always + [a.replace('@quick', quick) for a in args])
    except SystemExit as e:
        code = e.code if isinstance(e.code, int) else 0 if e.code is None else 1
        if isinstance(e.code, str):
            err.write(e.code + '\n')
    except BaseException:
        code = 1
        traceback.print_exc()
    finally:
        sys.stdout, sys.stderr = before
    return code, out.buffer.getvalue(), err.buffer.getvalue()


for line in questions:
    args = json.loads(line)
    code, out, err = answer(args)
    answers.write(b'%d %d %d\n' % (code, len(out), len(err)) + out + err)
    answers.flush()
    # Surge has its answer. Now there is time to clean up.
    del out, err
    tidy(args)
    gc.collect()
