#!/usr/bin/env python3
"""
Writes down which sites yt-dlp can read, so that Surge knows at once whether to ask it about a link.

    python3 -I tools/site_list.py app/src/main/assets/youtube/yt-dlp app/src/main/assets/youtube/sites

Every site reader in yt-dlp comes with example links; their hosts are the list. A site that isn't in it still
works: Surge asks yt-dlp about any page it finds nothing on itself.
"""
import re, sys
from urllib.parse import urlsplit

program, out = sys.argv[1:]
sys.path.insert(0, program)
from yt_dlp.extractor import extractors  # noqa: E402  (loads the readers themselves, not their short forms)
import importlib, pkgutil, yt_dlp.extractor as package  # noqa: E402
from yt_dlp.extractor.common import InfoExtractor  # noqa: E402

# Too much else is on these: only the parts of them that are named in full count.
WIDE = {'google.com', 'apple.com', 'amazon.com', 'amazon.in', 'microsoft.com', 'yahoo.com', 'yahoo.co.jp', 'github.com', 'wikipedia.org', 'bing.com', 'yandex.ru',
        'yandex.com', 'baidu.com', 'naver.com', 'qq.com', 'dropbox.com', 'mail.ru', 'live.com', 'sharepoint.com', 'nvidia.com', 'steampowered.com', 'steamcommunity.com',
        'youtube.com', 'youtu.be', 'web.archive.org', 'cloudfront.net', 'amazonaws.com', 'akamaihd.net', 'googleapis.com', 'example.com', 'localhost'}
SKIP = {'GenericIE', 'YoutubeWebArchiveIE', 'CommonMistakesIE', 'UnicodeBOMIE', 'GoogleDriveIE', 'GoogleDriveFolderIE', 'DropboxIE', 'MicrosoftEmbedIE'}

readers = set()


def walk(cls):
    for c in cls.__subclasses__():
        if c.__module__.startswith('yt_dlp.extractor') and c not in readers:
            readers.add(c)
            walk(c)


for m in pkgutil.walk_packages(package.__path__, package.__name__ + '.'):
    if 'lazy' in m.name: continue
    try: importlib.import_module(m.name)
    except Exception as e: print('skipped', m.name, type(e).__name__)
walk(InfoExtractor)
hosts = set()
for ie in readers:
    if ie.__name__ in SKIP or ie.__name__.lower().startswith('youtube') or ie.__module__.endswith(('unsupported', 'commonmistakes', '.youtube')) or not getattr(ie, '_WORKING', True): continue
    if not isinstance(getattr(ie, '_VALID_URL', None), (str, tuple, list)): continue
    tests = list(getattr(ie, '_TESTS', None) or []) + ([ie._TEST] if getattr(ie, '_TEST', None) else [])
    for t in tests:
        url = t.get('url') or ''
        if not url.startswith('http'): continue
        try:
            if not ie.suitable(url): continue
        except Exception: continue
        host = re.sub(r'^(www\d?|m|mobile)\.', '', (urlsplit(url).hostname or '').lower())
        if '.' in host and host not in WIDE and not re.fullmatch(r'[\d.]+', host): hosts.add(host)
# A name that ends in one that is there already adds nothing.
hosts = {h for h in hosts if not any(h.endswith('.' + p) for p in (h.split('.', i)[-1] for i in range(1, h.count('.'))) if p in hosts)}
with open(out, 'w') as f: f.write('\n'.join(sorted(hosts)) + '\n')
print(len(readers), 'readers,', len(hosts), 'hosts')
