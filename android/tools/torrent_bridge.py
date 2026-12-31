#!/usr/bin/env python3
"""
Fits libtorrent4j's bridge (the generated C++ between its Java classes and libtorrent) to libtorrent 2.1.3.

    python3 -I tools/torrent_bridge.py <libtorrent4j>/swig/libtorrent_jni.cpp <output>

Used by tools/torrent_library.sh. Stops with an error if the bridge isn't the one these changes were made for.
"""
import sys

source, out = sys.argv[1:]
code = open(source, encoding='utf-8').read()


def change(old, new, count=1):
    global code
    if code.count(old) != count: sys.exit(f'{code.count(old)} times instead of {count}: {old}')
    code = code.replace(old, new)


# The Java classes know the kinds of alerts of their own libtorrent, numbered 0 to 104, and fail on any newer one.
KNOWN_ALERTS = 105
change('#include "libtorrent_jni.h"\n', '#include "libtorrent_jni.h"\n#include <algorithm>\n#include <deque>\n#include <mutex>\n')
change('      (arg1)->pop_alerts(arg2);\n', '      (arg1)->pop_alerts(arg2);\n'
       '      arg2->erase(std::remove_if(arg2->begin(), arg2->end(), [](libtorrent::alert const* a)\n'
       f'        {{ return a->type() >= {KNOWN_ALERTS}; }}), arg2->end());\n')

# "Is there an alert": yes or no by now, not the alert. The Java side only looks whether it gets something.
change('        return self->wait_for_alert(libtorrent::milliseconds(max_wait));\n',
       '        return self->wait_for_alert(libtorrent::milliseconds(max_wait)) ? reinterpret_cast<libtorrent::alert*>(self) : nullptr;\n')

# Java gets the bare address of a torrent's file list, which is gone as soon as the torrent is. The last ones stay.
KEEP = '''
#include <deque>
#include <memory>
#include <mutex>
static libtorrent::torrent_info const* keep_torrent_info(std::shared_ptr<libtorrent::torrent_info const> ti) {
    static std::mutex mutex;
    static auto* kept = new std::deque<std::shared_ptr<libtorrent::torrent_info const>>();
    if (!ti) return nullptr;
    std::lock_guard<std::mutex> lock(mutex);
    for (auto const& k : *kept) if (k == ti) return ti.get();
    kept->push_back(ti);
    if (kept->size() > 16) kept->pop_front();
    return ti.get();
}
'''
first = 'SWIGINTERN libtorrent::torrent_info const *libtorrent_torrent_handle_torrent_file_ptr(libtorrent::torrent_handle *self){\n'
change(first, KEEP + first)
change('        return self->torrent_file().get();\n', '        return keep_torrent_info(self->torrent_file());\n')
change('        return self->torrent_file.lock().get();\n', '        return keep_torrent_info(self->torrent_file.lock());\n')

# Gone from libtorrent, and used by nothing in Surge.
change('        auto v = self->export_filenames();\n        return *reinterpret_cast<std::map<int, std::string>*>(&v);\n',
       '        throw std::runtime_error("not in this libtorrent");\n')
change('      result = ((libtorrent::torrent_info const *)arg1)->info((char const *)arg2);\n', '      throw std::runtime_error("not in this libtorrent");\n')
change('  result = (libtorrent::flags::bitfield_flag< unsigned int,libtorrent::peer_flags_tag > *)&libtorrent::peer_info::local_connection;\n',
       '  static libtorrent::peer_flags_t const local_connection(1u << 5);\n'
       '  result = (libtorrent::flags::bitfield_flag< unsigned int,libtorrent::peer_flags_tag > *)&local_connection;\n')

open(out, 'w', encoding='utf-8').write(code)
