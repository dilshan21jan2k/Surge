# Keeps yt-dlp loaded between questions: starting Python and yt-dlp anew takes longer than asking.
# Surge writes one line of JSON for every question, {"args": [...], "keep": true}, and gets lines back:
# {"o": printed}, {"e": message} and at the end {"end": exit code}. It ends when Surge closes its input.
import json
import os
import sys
import time

program = sys.argv[1]
sys.path.insert(0, program)
answers = os.fdopen(os.dup(sys.stdout.fileno()), 'wb')


def send(what):
    try:
        answers.write(json.dumps(what).encode() + b'\n')
        answers.flush()
    except OSError:
        os._exit(0)  # Surge is gone


class Out:
    """Stands in for the screen."""
    encoding, errors, mode = 'utf-8', 'replace', 'w'

    def __init__(self, name):
        self.name, self.rest = name, ''

    def write(self, text):
        self.rest += text
        while '\n' in self.rest:
            line, self.rest = self.rest.split('\n', 1)
            send({self.name: line})
        return len(text)

    def end(self):
        if self.rest:
            self.write('\n')

    def flush(self): pass
    def isatty(self): return False
    def writable(self): return True


questions = sys.stdin.buffer
sys.stdout, sys.stderr = Out('o'), Out('e')
# What yt-dlp starts itself must not read Surge's questions, or write between the answers.
nothing = os.open(os.devnull, os.O_RDWR)
os.dup2(nothing, 1)
sys.stdin = open(os.devnull)

import yt_dlp  # noqa: E402
from yt_dlp.utils import DownloadCancelled, DownloadError  # noqa: E402

try:  # Solving the puzzle in YouTube's player takes seconds the first time, and a moment once it's prepared.
    from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
    EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
except Exception:
    pass
try:  # Everything a question about YouTube needs, before the first one comes.
    with yt_dlp.YoutubeDL({'quiet': True, 'cachedir': False, 'no_warnings': True}) as y:
        y.get_info_extractor('Youtube')
        y._request_director.handlers  # noqa: B018
except Exception:
    pass

visitor = None  # who we are to YouTube, once it has asked
patience = 3


def come_back():
    """
    YouTube stops some connections and wants to know that nobody is a robot. Its answer has the id that every new visitor
    gets. A browser keeps that id and shows it the next time, yt-dlp comes as a stranger to every question. So the id is
    kept here too, for as long as this helper lives, and the question is asked again with it, twice at most. Some
    addresses aren't let in at all for a while, whoever comes: more questions would only be a burden then.
    """
    from yt_dlp.extractor.youtube import YoutubeIE
    respond = YoutubeIE._extract_player_response

    def refused(r):
        status = (r.get('playabilityStatus') if isinstance(r, dict) else None) or {}
        return status.get('status') == 'LOGIN_REQUIRED' and 'not a bot' in str(status.get('reason')).replace('\u2019', "'")

    def responding(self, *a, **k):
        global visitor, patience
        for n in range(patience):
            shown = visitor
            if shown:
                k['visitor_data'] = shown
            r = respond(self, *a, **k)
            if not refused(r):
                patience = 3
                return r
            visitor = shown or (r.get('responseContext') or {}).get('visitorData')
            if n < patience - 1:
                time.sleep(0.4 * (n + 1))
        # It means it: from now on every question is asked once, until one is answered.
        if shown:
            visitor = None
        patience = 1
        return r
    YoutubeIE._extract_player_response = responding


try:
    come_back()
except Exception:
    pass  # a newer yt-dlp does it in another way

kept = {}


def ask(args, keep):
    """Like yt_dlp.main, without ending the program. Kept: open connections, and what YouTube said about its player."""
    key = json.dumps(args[:-1])
    y = kept.pop(key, None) if keep else None
    if y is None:
        _, opts, _, params = yt_dlp.parse_options(args)
        try:
            yt_dlp.plugin_dirs.value = opts.plugin_dirs
        except AttributeError:
            pass
        y = yt_dlp.YoutubeDL(params)
        y.asked = 0
    y._download_retcode, y.asked = 0, y.asked + 1
    good = False
    try:
        code = y.download(args[-1:])
        good = code == 0
        return code
    except DownloadCancelled:
        return 101
    except DownloadError:
        return 1
    finally:
        if keep and good and y.asked < 25:
            while len(kept) > 2:
                kept.pop(next(iter(kept))).close()
            kept[key] = y
        else:
            y.close()


send({'ready': yt_dlp.version.__version__})
while True:
    line = questions.readline()
    if not line:
        break
    try:
        q = json.loads(line)
        code = ask(q['args'], q.get('keep', False))
    except SystemExit as e:
        code = e.code if isinstance(e.code, int) else 2
    except Exception:
        import traceback
        traceback.print_exc()
        code = 1
    sys.stdout.end()
    sys.stderr.end()
    send({'end': code})
