#!/usr/bin/env python3
"""
Prepares what Surge needs to read YouTube links: yt-dlp, and the small Python that runs it.

    python3 -I tools/youtube_runtime.py library-0.18.1.aar yt-dlp app/src/main [abi ...]

The Python (3.12, PSF license) and QuickJS (MIT) programs were built for Android by Termux and are published in
io.github.junkfood02.youtubedl-android:library on Maven Central. Only those programs are taken from it. Parts
that yt-dlp doesn't use for YouTube are left out, and the parts that are the same for every phone are stored once.
"""
import hashlib, io, re, struct, sys, zipfile

aar, ytdlp, out, *abis = sys.argv[1:]
abis = abis or ['arm64-v8a', 'armeabi-v7a']

PY = 'usr/lib/python3.12/'
SKIP_DIRS = ('lib2to3', 'idlelib', 'tkinter', 'turtledemo', 'ensurepip', 'venv', 'test', 'curses', 'dbm', 'sqlite3', 'wsgiref',
             'pydoc_data', 'site-packages', 'config-3.12', 'unittest')
SKIP_FILES = ('pydoc.py', 'doctest.py', 'pdb.py', 'pickletools.py', 'turtle.py', 'mailbox.py', '_pydecimal.py', '_pyio.py', 'antigravity.py', 'this.py')
SKIP_MODULES = re.compile(r'^(_test|_ctypes_test|_xx|xx|_curses|readline|_gdbm|_dbm|_crypt|ossaudiodev|audioop|_sqlite3|_lsprof|syslog)')


def needed(data):
    """The libraries an ELF file asks for (its DT_NEEDED entries)."""
    is64 = data[4] == 2
    u = lambda f, o: struct.unpack_from('<' + f, data, o)[0]
    phoff, size, count = (u('Q', 32), u('H', 54), u('H', 56)) if is64 else (u('I', 28), u('H', 42), u('H', 44))
    loads, dyn = [], None
    for i in range(count):
        p = phoff + i * size
        kind = u('I', p)
        off, addr, length = (u('Q', p + 8), u('Q', p + 16), u('Q', p + 32)) if is64 else (u('I', p + 4), u('I', p + 8), u('I', p + 16))
        if kind == 1: loads.append((addr, off, length))
        if kind == 2: dyn = (off, length)
    names, strings = [], 0
    step, word = (16, 'Q') if is64 else (8, 'I')
    for o in range(dyn[0], dyn[0] + dyn[1], step):
        tag, value = u(word, o), u(word, o + step // 2)
        if tag == 1: names.append(value)
        if tag == 5: strings = value
    base = next(off + strings - addr for addr, off, length in loads if addr <= strings < addr + length)
    return [data[base + n:data.index(b'\0', base + n)].decode() for n in names]


def write(path, files):
    import os
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name in sorted(files):
            info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, files[name])
    print(f'{path}: {len(files)} files, {sum(map(len, files.values())) >> 10} KB, packed {os.path.getsize(path) >> 10} KB')


common = {}
with zipfile.ZipFile(aar) as lib:
    for n, abi in enumerate(abis):
        root = zipfile.ZipFile(io.BytesIO(lib.read(f'jni/{abi}/libpython.zip.so')))
        infos = {i.filename: i for i in root.infolist() if not i.is_dir()}

        def read(name):
            """A file's content; links inside the archive are followed."""
            for _ in range(5):
                i = infos[name]
                if i.external_attr >> 28 != 0xA: return root.read(i)
                name = name.rsplit('/', 1)[0] + '/' + root.read(i).decode()
            raise ValueError(name)

        own = {}
        for name in infos:
            if name.startswith(PY):
                rest = name[len(PY):]
                if rest.startswith('lib-dynload/'):
                    if not SKIP_MODULES.match(rest[12:]): own['lib/python3.12/' + rest] = read(name)
                elif rest.split('/')[0] not in SKIP_DIRS and rest not in SKIP_FILES and rest.endswith('.py') and '/test' not in rest:
                    data = read(name)
                    if rest.startswith('_sysconfigdata'): own['lib/python3.12/' + rest] = data
                    elif n == 0: common['lib/python3.12/' + rest] = data
                    elif common.get('lib/python3.12/' + rest) != data: raise SystemExit(f'{rest} differs between phone types')
        if n == 0: common['cert.pem'] = read('usr/etc/tls/cert.pem')
        # Then the libraries these need, and the ones those need.
        launcher = lib.read(f'jni/{abi}/libpython.so')
        todo = [launcher] + [d for f, d in own.items() if f.endswith('.so')]
        while todo:
            for name in needed(todo.pop()):
                if 'usr/lib/' + name in infos and 'lib/' + name not in own:
                    own['lib/' + name] = read('usr/lib/' + name)
                    todo.append(own['lib/' + name])
                elif 'usr/lib/' + name not in infos and name not in ('libc.so', 'libm.so', 'libdl.so', 'liblog.so'):
                    raise SystemExit(f'{abi}: {name} is missing')
        write(f'{out}/jniLibs/{abi}/libpyparts.so', own)
        for f in ('libpython.so', 'libqjs.so'):
            with open(f'{out}/jniLibs/{abi}/{f}', 'wb') as o: o.write(lib.read(f'jni/{abi}/{f}'))
write(f'{out}/assets/youtube/python.zip', common)
data = open(ytdlp, 'rb').read()
with open(f'{out}/assets/youtube/yt-dlp', 'wb') as o: o.write(data)
print('yt-dlp', hashlib.sha256(data).hexdigest())
version = re.search(rb"__version__ = '([\d.]+)'", zipfile.ZipFile(io.BytesIO(data)).read('yt_dlp/version.py')).group(1).decode()
open(f'{out}/assets/youtube/version', 'w').write(version + '\n')
open(f'{out}/assets/youtube/sha256', 'w').write(hashlib.sha256(data).hexdigest() + '\n')
