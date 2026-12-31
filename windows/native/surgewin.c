/*
 * What Surge asks of Windows itself. The other side is platform/Win.kt.
 * x86_64-w64-mingw32-gcc; see tools/windows_parts.sh.
 */
#define UNICODE
#define _UNICODE
#define COBJMACROS
#define _WIN32_WINNT 0x0A00
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <windowsx.h>
#include <initguid.h>
#include <iphlpapi.h>
#include <shobjidl.h>
#include <shlobj.h>
#include <shellapi.h>
#include <knownfolders.h>
#include <netlistmgr.h>
#include <dwmapi.h>
#include <powrprof.h>
#include <stdlib.h>
#include <string.h>
#include <jni.h>

#define FN(type, name) JNIEXPORT type JNICALL Java_com_surge_dm_platform_Win_##name
#define ENV JNIEnv *e, jclass c

static JavaVM *vm;
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *v, void *x) { (void)x; vm = v; return JNI_VERSION_1_8; }

/* Java's text as Windows wants it. To be freed. */
static wchar_t *text(JNIEnv *e, jstring s) {
    jsize n = s ? (*e)->GetStringLength(e, s) : 0;
    wchar_t *t = calloc((size_t)n + 1, sizeof *t);
    if (t && n) (*e)->GetStringRegion(e, s, 0, n, (jchar *)t);
    return t;
}
static jstring back(JNIEnv *e, const wchar_t *t) { return t ? (*e)->NewString(e, (const jchar *)t, (jsize)wcslen(t)) : NULL; }

/* COM for as long as one call takes. */
static BOOL com_in(DWORD kind) { return SUCCEEDED(CoInitializeEx(NULL, kind | COINIT_DISABLE_OLE1DDE)); }
static void com_out(BOOL in) { if (in) CoUninitialize(); }

/* ── The computer ── */

FN(jint, nBootId)(ENV) {
    (void)e; (void)c;
    DWORD v = 0, n = sizeof v;
    return RegGetValueW(HKEY_LOCAL_MACHINE, L"SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Memory Management\\PrefetchParameters", L"BootId", RRF_RT_REG_DWORD, NULL, &v, &n) == ERROR_SUCCESS ? (jint)v : 0;
}

FN(jboolean, nOnline)(ENV) {
    (void)e; (void)c;
    /* Asks only which way a packet would go; none is sent. */
    DWORD i;
    struct sockaddr_in four = { .sin_family = AF_INET };
    four.sin_addr.s_addr = htonl(0x08080808);
    if (GetBestInterfaceEx((struct sockaddr *)&four, &i) == NO_ERROR) return JNI_TRUE;
    struct sockaddr_in6 six = { .sin6_family = AF_INET6 };
    static const unsigned char far6[16] = { 0x20, 0x01, 0x48, 0x60, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0x88, 0x88 };
    memcpy(&six.sin6_addr, far6, 16);
    return GetBestInterfaceEx((struct sockaddr *)&six, &i) == NO_ERROR;
}

FN(jboolean, nMetered)(ENV) {
    (void)e; (void)c;
    BOOL in = com_in(COINIT_MULTITHREADED);
    INetworkCostManager *m = NULL;
    DWORD cost = 0;
    if (SUCCEEDED(CoCreateInstance(&CLSID_NetworkListManager, NULL, CLSCTX_ALL, &IID_INetworkCostManager, (void **)&m)) && m) {
        if (FAILED(INetworkCostManager_GetCost(m, &cost, NULL))) cost = 0;
        INetworkCostManager_Release(m);
    }
    com_out(in);
    /* fixed, variable, over the limit, roaming */
    return (cost & (0x2 | 0x4 | 0x10000 | 0x40000)) != 0;
}

FN(jboolean, nAwaitNetworkChange)(ENV) { (void)e; (void)c; return NotifyAddrChange(NULL, NULL) == NO_ERROR; }

FN(void, nStayAwake)(ENV, jboolean on) { (void)e; (void)c; SetThreadExecutionState(ES_CONTINUOUS | (on ? ES_SYSTEM_REQUIRED : 0)); }

FN(jlong, nIdleMs)(ENV) {
    (void)e; (void)c;
    LASTINPUTINFO l = { .cbSize = sizeof l };
    return GetLastInputInfo(&l) ? (jlong)(DWORD)(GetTickCount() - l.dwTime) : 0;
}

FN(jboolean, nFullScreen)(ENV) {
    (void)e; (void)c;
    QUERY_USER_NOTIFICATION_STATE s;
    return SUCCEEDED(SHQueryUserNotificationState(&s)) && (s == QUNS_BUSY || s == QUNS_RUNNING_D3D_FULL_SCREEN || s == QUNS_PRESENTATION_MODE);
}

/* Windows wants a program to say that it means to turn the computer off. */
static void may_turn_off(void) {
    HANDLE t;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &t)) return;
    TOKEN_PRIVILEGES p = { .PrivilegeCount = 1 };
    p.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
    if (LookupPrivilegeValueW(NULL, SE_SHUTDOWN_NAME, &p.Privileges[0].Luid)) AdjustTokenPrivileges(t, FALSE, &p, 0, NULL, NULL);
    CloseHandle(t);
}
FN(jboolean, nSleep)(ENV) { (void)e; (void)c; may_turn_off(); return SetSuspendState(FALSE, FALSE, FALSE) != 0; }
/* Without force: a program with work that isn't saved can still stop it. */
FN(jboolean, nTurnOff)(ENV) {
    (void)e; (void)c;
    may_turn_off();
    return ExitWindowsEx(EWX_POWEROFF | EWX_HYBRID_SHUTDOWN, SHTDN_REASON_MAJOR_APPLICATION | SHTDN_REASON_MINOR_OTHER | SHTDN_REASON_FLAG_PLANNED) != 0;
}

/* ── Look ── */

static DWORD reg_number(const wchar_t *key, const wchar_t *name, DWORD otherwise) {
    DWORD v, n = sizeof v;
    return RegGetValueW(HKEY_CURRENT_USER, key, name, RRF_RT_REG_DWORD, NULL, &v, &n) == ERROR_SUCCESS ? v : otherwise;
}
FN(jint, nAccent)(ENV) {
    (void)e; (void)c;
    DWORD none = 0x01000000, v = reg_number(L"Software\\Microsoft\\Windows\\DWM", L"AccentColor", none);
    if (v != none) return (jint)(((v & 0xFF) << 16) | (v & 0xFF00) | ((v >> 16) & 0xFF));
    BOOL solid;
    return SUCCEEDED(DwmGetColorizationColor(&v, &solid)) ? (jint)(v & 0xFFFFFF) : -1;
}
/* The picture on the desktop, or its colour as "#RRGGBB" if there is none. */
FN(jstring, nWallpaper)(ENV) {
    (void)c;
    wchar_t p[1024] = L"";
    if (SystemParametersInfoW(SPI_GETDESKWALLPAPER, 1024, p, 0) && *p) return back(e, p);
    COLORREF v = GetSysColor(COLOR_DESKTOP);
    _snwprintf(p, 16, L"#%02X%02X%02X", GetRValue(v), GetGValue(v), GetBValue(v));
    return back(e, p);
}
FN(jboolean, nDark)(ENV) { (void)e; (void)c; return reg_number(L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", L"AppsUseLightTheme", 1) == 0; }

/* ── Files ── */

FN(jstring, nDownloads)(ENV) {
    (void)c;
    PWSTR p = NULL;
    jstring r = SUCCEEDED(SHGetKnownFolderPath(&FOLDERID_Downloads, 0, NULL, &p)) ? back(e, p) : NULL;
    CoTaskMemFree(p);
    return r;
}

FN(jboolean, nOpen)(ENV, jstring path) {
    (void)c;
    wchar_t *p = text(e, path), *folder = p ? _wcsdup(p) : NULL;
    if (!folder) { free(p); return JNI_FALSE; }
    /* A program finds its own files where it is. */
    wchar_t *cut = wcsrchr(folder, L'\\');
    BOOL file = GetFileAttributesW(p) != INVALID_FILE_ATTRIBUTES;
    if (cut) *cut = 0;
    BOOL in = com_in(COINIT_APARTMENTTHREADED);
    SHELLEXECUTEINFOW x = { .cbSize = sizeof x, .fMask = SEE_MASK_NOASYNC, .lpFile = p, .lpDirectory = file && cut ? folder : NULL, .nShow = SW_SHOWNORMAL };
    BOOL ok = ShellExecuteExW(&x);
    com_out(in);
    free(p); free(folder);
    return ok != 0;
}

FN(jboolean, nReveal)(ENV, jstring path) {
    (void)c;
    wchar_t *p = text(e, path);
    BOOL in = com_in(COINIT_APARTMENTTHREADED), ok = FALSE;
    PIDLIST_ABSOLUTE id = NULL;
    if (p && SUCCEEDED(SHParseDisplayName(p, NULL, &id, 0, NULL))) { ok = SUCCEEDED(SHOpenFolderAndSelectItems(id, 0, NULL, 0)); CoTaskMemFree(id); }
    com_out(in);
    free(p);
    return ok != 0;
}

static jstring pick(JNIEnv *e, jlong window, const wchar_t *from, const wchar_t *title, const wchar_t *kind, const wchar_t *pattern) {
    BOOL in = com_in(COINIT_APARTMENTTHREADED);
    IFileOpenDialog *d = NULL;
    jstring r = NULL;
    if (SUCCEEDED(CoCreateInstance(&CLSID_FileOpenDialog, NULL, CLSCTX_INPROC_SERVER, &IID_IFileOpenDialog, (void **)&d)) && d) {
        FILEOPENDIALOGOPTIONS o = 0;
        IFileOpenDialog_GetOptions(d, &o);
        IFileOpenDialog_SetOptions(d, o | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR | FOS_PATHMUSTEXIST | (pattern ? FOS_FILEMUSTEXIST : FOS_PICKFOLDERS));
        IFileOpenDialog_SetTitle(d, title);
        if (pattern) { COMDLG_FILTERSPEC f[2] = { { kind, pattern }, { L"All files", L"*.*" } }; IFileOpenDialog_SetFileTypes(d, 2, f); }
        IShellItem *at = NULL;
        if (from && *from && SUCCEEDED(SHCreateItemFromParsingName(from, NULL, &IID_IShellItem, (void **)&at)) && at) { IFileOpenDialog_SetFolder(d, at); IShellItem_Release(at); }
        HWND owner = (HWND)(intptr_t)window;
        IShellItem *it = NULL;
        if (SUCCEEDED(IFileOpenDialog_Show(d, IsWindow(owner) ? owner : NULL)) && SUCCEEDED(IFileOpenDialog_GetResult(d, &it)) && it) {
            PWSTR p = NULL;
            if (SUCCEEDED(IShellItem_GetDisplayName(it, SIGDN_FILESYSPATH, &p))) { r = back(e, p); CoTaskMemFree(p); }
            IShellItem_Release(it);
        }
        IFileOpenDialog_Release(d);
    }
    com_out(in);
    return r;
}
FN(jstring, nPickFolder)(ENV, jlong window, jstring from, jstring title) {
    (void)c;
    wchar_t *f = text(e, from), *t = text(e, title);
    jstring r = pick(e, window, f, t, NULL, NULL);
    free(f); free(t);
    return r;
}
FN(jstring, nPickFile)(ENV, jlong window, jstring title, jstring kind, jstring pattern) {
    (void)c;
    wchar_t *t = text(e, title), *k = text(e, kind), *p = text(e, pattern);
    jstring r = pick(e, window, NULL, t, k, p);
    free(t); free(k); free(p);
    return r;
}

FN(jintArray, nIcon)(ENV, jstring path, jint side, jboolean preview) {
    (void)c;
    if (side < 16 || side > 1024) return NULL;
    wchar_t *p = text(e, path);
    BOOL in = com_in(COINIT_APARTMENTTHREADED);
    IShellItemImageFactory *f = NULL;
    HBITMAP b = NULL;
    jintArray r = NULL;
    if (p && SUCCEEDED(SHCreateItemFromParsingName(p, NULL, &IID_IShellItemImageFactory, (void **)&f)) && f) {
        SIZE s = { side, side };
        if (FAILED(IShellItemImageFactory_GetImage(f, s, preview ? SIIGBF_THUMBNAILONLY : SIIGBF_ICONONLY, &b))) b = NULL;
        IShellItemImageFactory_Release(f);
    }
    BITMAP m;
    if (b && GetObjectW(b, sizeof m, &m) && m.bmWidth > 0 && m.bmHeight > 0 && m.bmWidth <= 4096 && m.bmHeight <= 4096) {
        int w = m.bmWidth, h = m.bmHeight;
        DWORD *px = malloc((size_t)w * h * 4);
        BITMAPINFO i = { .bmiHeader = { .biSize = sizeof(BITMAPINFOHEADER), .biWidth = w, .biHeight = -h, .biPlanes = 1, .biBitCount = 32 } };
        HDC dc = GetDC(NULL);
        if (px && GetDIBits(dc, b, 0, h, px, &i, DIB_RGB_COLORS) == h) {
            /* Where something is painted. A small icon stands in the corner of a big empty square. */
            int x0 = w, y0 = h, x1 = -1, y1 = -1;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (px[y * w + x] >> 24) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
            if (x1 < 0) { for (int k = 0; k < w * h; k++) px[k] |= 0xFF000000; }
            if (x1 < 0 || preview) { x0 = 0; y0 = 0; x1 = w - 1; y1 = h - 1; }
            int cw = x1 - x0 + 1, ch = y1 - y0 + 1;
            if ((r = (*e)->NewIntArray(e, 2 + cw * ch))) {
                jint head[2] = { cw, ch };
                (*e)->SetIntArrayRegion(e, r, 0, 2, head);
                for (int y = 0; y < ch; y++) (*e)->SetIntArrayRegion(e, r, 2 + y * cw, cw, (jint *)px + (y0 + y) * w + x0);
            }
        }
        ReleaseDC(NULL, dc);
        free(px);
    }
    if (b) DeleteObject(b);
    com_out(in);
    free(p);
    return r;
}

/* ── Settings of this user ── */

static volatile LONG links_new;

/* "HKCU\Software\…" → the root, and the rest of it. */
static const wchar_t *root(const wchar_t *key, HKEY *r) {
    if (!key) return NULL;
    if (!wcsncmp(key, L"HKCU\\", 5)) { *r = HKEY_CURRENT_USER; return key + 5; }
    if (!wcsncmp(key, L"HKLM\\", 5)) { *r = HKEY_LOCAL_MACHINE; return key + 5; }
    return NULL;
}
static wchar_t *reg_text(HKEY r, const wchar_t *sub, const wchar_t *name) {
    DWORD kind = 0, n = 0;
    if (RegGetValueW(r, sub, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ | RRF_RT_REG_DWORD, &kind, NULL, &n) != ERROR_SUCCESS) return NULL;
    n += 64;
    wchar_t *t = calloc(1, n + sizeof *t);
    if (!t) return NULL;
    if (RegGetValueW(r, sub, name, RRF_RT_REG_SZ | RRF_RT_REG_EXPAND_SZ | RRF_RT_REG_DWORD, &kind, t, &n) != ERROR_SUCCESS) { free(t); return NULL; }
    if (kind == REG_DWORD) { DWORD v = *(DWORD *)t; _snwprintf(t, 16, L"%lu", v); }
    return t;
}
FN(jstring, nRegText)(ENV, jstring key, jstring name) {
    (void)c;
    wchar_t *k = text(e, key), *n = text(e, name), *t = NULL;
    HKEY r; const wchar_t *sub = root(k, &r);
    if (sub) t = reg_text(r, sub, n);
    jstring s = back(e, t);
    free(t); free(k); free(n);
    return s;
}
static BOOL set_reg(const wchar_t *key, const wchar_t *name, const wchar_t *value) {
    HKEY r, k; const wchar_t *sub = root(key, &r);
    if (!sub || r != HKEY_CURRENT_USER) return FALSE;
    /* What is there already isn't written again: Windows paints all its icons anew when kinds of files change. */
    wchar_t *old = reg_text(r, sub, name);
    BOOL same = old && !wcscmp(old, value);
    free(old);
    if (same) return TRUE;
    if (RegCreateKeyExW(r, sub, 0, NULL, 0, KEY_SET_VALUE, NULL, &k, NULL) != ERROR_SUCCESS) return FALSE;
    LSTATUS s = RegSetValueExW(k, name, 0, REG_SZ, (const BYTE *)value, (DWORD)((wcslen(value) + 1) * sizeof *value));
    RegCloseKey(k);
    if (s == ERROR_SUCCESS) InterlockedExchange(&links_new, 1);
    return s == ERROR_SUCCESS;
}
FN(jboolean, nSetRegText)(ENV, jstring key, jstring name, jstring value) {
    (void)c;
    wchar_t *k = text(e, key), *n = text(e, name), *v = text(e, value);
    BOOL ok = k && n && v && set_reg(k, n, v);
    free(k); free(n); free(v);
    return ok != 0;
}
FN(jboolean, nSetRegEmpty)(ENV, jstring key, jstring name) {
    (void)c;
    wchar_t *k = text(e, key), *n = text(e, name);
    BOOL ok = k && n && set_reg(k, n, L"");
    free(k); free(n);
    return ok != 0;
}
FN(jboolean, nDeleteReg)(ENV, jstring key, jstring name) {
    (void)c;
    wchar_t *k = text(e, key), *n = text(e, name);
    HKEY r; const wchar_t *sub = root(k, &r);
    BOOL ok = sub && r == HKEY_CURRENT_USER && RegDeleteKeyValueW(r, sub, n) == ERROR_SUCCESS;
    if (ok) InterlockedExchange(&links_new, 1);
    free(k); free(n);
    return ok != 0;
}
FN(jboolean, nDeleteRegTree)(ENV, jstring key) {
    (void)c;
    wchar_t *k = text(e, key);
    static const wchar_t only[] = L"HKCU\\Software\\Classes\\";
    /* Never more than one kind of file or link. */
    BOOL ok = k && !wcsncmp(k, only, wcslen(only)) && k[wcslen(only)] && RegDeleteTreeW(HKEY_CURRENT_USER, k + 5) == ERROR_SUCCESS;
    if (ok) InterlockedExchange(&links_new, 1);
    free(k);
    return ok != 0;
}
FN(void, nLinksChanged)(ENV) { (void)e; (void)c; if (InterlockedExchange(&links_new, 0)) SHChangeNotify(SHCNE_ASSOCCHANGED, SHCNF_IDLIST, NULL, NULL); }

/* ── What other programs tell Surge ── */

#define LISTENER L"SurgeListener"
#define WORDS 0x53555247 /* "SURG" */
#define PAINT_BAR (WM_APP + 1)
#define COLORS 1

static jobject to;
static jmethodID m_copied, m_started, m_ending, m_colors, m_buttons;
static HWND listener;
static struct { HWND window; float share; int state; } bar;

static JNIEnv *here(void) { JNIEnv *e = NULL; return vm && (*vm)->GetEnv(vm, (void **)&e, JNI_VERSION_1_8) == JNI_OK ? e : NULL; }
static void tell(jmethodID m) {
    JNIEnv *e = here();
    if (!e || !to) return;
    (*e)->CallVoidMethod(e, to, m);
    if ((*e)->ExceptionCheck(e)) (*e)->ExceptionClear(e);
}

static void paint_bar(void) {
    static ITaskbarList3 *l;
    if (!l) {
        if (FAILED(CoCreateInstance(&CLSID_TaskbarList, NULL, CLSCTX_INPROC_SERVER, &IID_ITaskbarList3, (void **)&l))) { l = NULL; return; }
        if (FAILED(ITaskbarList3_HrInit(l))) { ITaskbarList3_Release(l); l = NULL; return; }
    }
    if (!IsWindow(bar.window)) return;
    if (bar.share < 0) { ITaskbarList3_SetProgressState(l, bar.window, TBPF_NOPROGRESS); return; }
    ITaskbarList3_SetProgressState(l, bar.window, bar.state == 2 ? TBPF_ERROR : bar.state == 1 ? TBPF_PAUSED : TBPF_NORMAL);
    ITaskbarList3_SetProgressValue(l, bar.window, (ULONGLONG)(bar.share * 1000), 1000);
}

static LRESULT CALLBACK listen_proc(HWND w, UINT m, WPARAM wp, LPARAM lp) {
    switch (m) {
    case WM_CREATE:
        AddClipboardFormatListener(w);
        return 0;
    case WM_CLIPBOARDUPDATE: tell(m_copied); return 0;
    case WM_COPYDATA: {
        const COPYDATASTRUCT *d = (const COPYDATASTRUCT *)lp;
        JNIEnv *e = here();
        if (!d || d->dwData != WORDS || d->cbData > 4 << 20 || !e || !to) return FALSE;
        jstring s = (*e)->NewString(e, d->lpData, (jsize)(d->cbData / sizeof(jchar)));
        BOOL taken = s && (*e)->CallBooleanMethod(e, to, m_started, s);
        if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); taken = FALSE; }
        if (s) (*e)->DeleteLocalRef(e, s);
        return taken;
    }
    case WM_QUERYENDSESSION: return TRUE;
    /* It's final now. Windows waits for a few seconds, as long as this doesn't return. */
    case WM_ENDSESSION: if (wp) tell(m_ending); return 0;
    case WM_SETTINGCHANGE: if (wp == SPI_SETDESKWALLPAPER) { SetTimer(w, COLORS, 1000, NULL); break; } if (!lp || wcscmp((const wchar_t *)lp, L"ImmersiveColorSet")) break; /* fallthrough */
    case WM_DWMCOLORIZATIONCOLORCHANGED: SetTimer(w, COLORS, 250, NULL); break;
    case WM_TIMER: if (wp == COLORS) { KillTimer(w, COLORS); tell(m_colors); return 0; } break;
    case PAINT_BAR: paint_bar(); return 0;
    }
    return DefWindowProcW(w, m, wp, lp);
}

FN(void, nListen)(ENV, jobject who) {
    (void)c;
    jclass k = (*e)->GetObjectClass(e, who);
    m_copied = (*e)->GetMethodID(e, k, "copied", "()V");
    m_started = (*e)->GetMethodID(e, k, "started", "(Ljava/lang/String;)Z");
    m_ending = (*e)->GetMethodID(e, k, "ending", "()V");
    m_colors = (*e)->GetMethodID(e, k, "colors", "()V");
    m_buttons = (*e)->GetMethodID(e, k, "buttons", "(I)V");
    if ((*e)->ExceptionCheck(e)) return;
    to = (*e)->NewGlobalRef(e, who);
    CoInitializeEx(NULL, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
    HINSTANCE h = GetModuleHandleW(NULL);
    WNDCLASSEXW w = { .cbSize = sizeof w, .lpfnWndProc = listen_proc, .hInstance = h, .lpszClassName = LISTENER };
    RegisterClassExW(&w);
    /* Never shown. Not a "message-only" window: those aren't told that the session ends. */
    listener = CreateWindowExW(WS_EX_TOOLWINDOW, LISTENER, L"Surge", WS_POPUP, 0, 0, 0, 0, NULL, NULL, h, NULL);
    if (!listener) return;
    if (bar.window) PostMessageW(listener, PAINT_BAR, 0, 0);
    MSG m;
    while (GetMessageW(&m, NULL, 0, 0) > 0) { TranslateMessage(&m); DispatchMessageW(&m); }
}

FN(jstring, nClipboard)(ENV) {
    (void)c;
    BOOL in = FALSE;
    /* Another program may be reading it at this moment. */
    for (int i = 0; i < 10 && !(in = OpenClipboard(listener)); i++) Sleep(20);
    if (!in) return NULL;
    jstring r = NULL;
    BOOL secret = IsClipboardFormatAvailable(RegisterClipboardFormatW(L"ExcludeClipboardContentFromMonitorProcessing")) || IsClipboardFormatAvailable(RegisterClipboardFormatW(L"Clipboard Viewer Ignore"));
    HANDLE h = secret ? NULL : GetClipboardData(RegisterClipboardFormatW(L"CanIncludeInClipboardHistory"));
    if (h && GlobalSize(h) >= sizeof(DWORD)) { const DWORD *v = GlobalLock(h); if (v) { secret = *v == 0; GlobalUnlock(h); } }
    if (!secret && (h = GetClipboardData(CF_UNICODETEXT))) {
        const wchar_t *t = GlobalLock(h);
        if (t) {
            size_t most = GlobalSize(h) / sizeof *t, n = 0;
            if (most > 200000) most = 200000;
            while (n < most && t[n]) n++;
            r = (*e)->NewString(e, (const jchar *)t, (jsize)n);
            GlobalUnlock(h);
        }
    }
    CloseClipboard();
    return r;
}

/* ── Windows (the kind with a frame) ── */

#define OLD L"Surge.Before"
#define HOLES 16
static SRWLOCK lock = SRWLOCK_INIT;
static struct { int top, holes; RECT hole[HOLES], button[3]; } title;
static int buttons; /* what Java was told last */

static UINT dpi(HWND w) { UINT d = GetDpiForWindow(w); return d ? d : 96; }
/* How far a window that fills the screen reaches over its edges. */
static int over(HWND w) { UINT d = dpi(w); return GetSystemMetricsForDpi(SM_CYSIZEFRAME, d) + GetSystemMetricsForDpi(SM_CXPADDEDBORDER, d); }

static void show_buttons(int s) {
    if (s == buttons) return;
    buttons = s;
    JNIEnv *e = here();
    if (!e || !to) return;
    (*e)->CallVoidMethod(e, to, m_buttons, (jint)s);
    if ((*e)->ExceptionCheck(e)) (*e)->ExceptionClear(e);
}
static int button_of(WPARAM hit) { return hit == HTMINBUTTON ? 1 : hit == HTMAXBUTTON ? 2 : hit == HTCLOSE ? 3 : 0; }

/* What is at this point of the window's own picture (screen coordinates): a part of the title bar, or 0. */
static int zone(HWND w, LPARAM at) {
    POINT p = { GET_X_LPARAM(at), GET_Y_LPARAM(at) };
    RECT c;
    ScreenToClient(w, &p);
    GetClientRect(w, &c);
    if (!PtInRect(&c, p)) return 0;
    if (!IsZoomed(w)) {
        int edge = MulDiv(6, dpi(w), 96), corner = 2 * edge;
        if (p.y < edge) return p.x < corner ? HTTOPLEFT : p.x >= c.right - corner ? HTTOPRIGHT : HTTOP;
    }
    int r = 0;
    AcquireSRWLockShared(&lock);
    BOOL hole = FALSE;
    for (int i = 0; i < title.holes && !hole; i++) hole = PtInRect(&title.hole[i], p);
    if (!hole) {
        static const int hit[3] = { HTMINBUTTON, HTMAXBUTTON, HTCLOSE };
        for (int i = 0; i < 3 && !r; i++) if (PtInRect(&title.button[i], p)) r = hit[i];
        if (!r && p.y < title.top) r = HTCAPTION;
    }
    ReleaseSRWLockShared(&lock);
    return r;
}

/* The window goes away. */
static void leave(HWND w, WNDPROC mine, WNDPROC old) {
    if (GetWindowLongPtrW(w, GWLP_WNDPROC) == (LONG_PTR)mine) SetWindowLongPtrW(w, GWLP_WNDPROC, (LONG_PTR)old);
    RemovePropW(w, OLD);
}
/* The part of Surge's window that is painted on. The mouse goes through it where the title bar is. */
static LRESULT CALLBACK inner_proc(HWND w, UINT m, WPARAM wp, LPARAM lp) {
    WNDPROC old = (WNDPROC)GetPropW(w, OLD);
    if (!old) return DefWindowProcW(w, m, wp, lp);
    if (m == WM_NCHITTEST) { HWND top = GetAncestor(w, GA_ROOT); if (top && zone(top, lp)) return HTTRANSPARENT; }
    if (m == WM_NCDESTROY) leave(w, inner_proc, old);
    return CallWindowProcW(old, w, m, wp, lp);
}
static HMODULE module_of(LONG_PTR f) {
    HMODULE m = NULL;
    return f && GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, (LPCWSTR)f, &m) ? m : NULL;
}
/* Skia (skiko, which paints the window) stands before the same windows, to paint while their size is changed. It has to stay the
   first: it only leaves if it is, and would else be called in circles once it comes back, after the graphics driver was started anew.
   It also has to see the size Surge gives the window. So Surge goes in between: what Skia calls next is in the first two fields
   of what it keeps for its window (LiveResizeState in directXRenderer.cc of skiko 0.156.1), followed by the two windows. */
static LONG_PTR *behind_skia(HWND w, LONG_PTR now) {
    LONG_PTR *s = (LONG_PTR *)GetPropW(w, L"SkikoLiveResizeState");
    HMODULE skia = GetModuleHandleW(L"skiko-windows-x64.dll");
    if (!s || !skia || module_of(now) != skia) return NULL;
    LONG_PTR *next = s[2] == (LONG_PTR)w ? s : s[3] == (LONG_PTR)w ? s + 1 : NULL;
    /* Next is Java's window, which is called by way of COMCTL32. */
    HMODULE m = next ? module_of(*next) : NULL;
    return m && m != skia ? next : NULL;
}
static BOOL stand_before(HWND w, WNDPROC mine) {
    if (GetPropW(w, OLD)) return TRUE;
    LONG_PTR now = GetWindowLongPtrW(w, GWLP_WNDPROC);
    if (!now) return FALSE;
    LONG_PTR *next = behind_skia(w, now);
    if (!SetPropW(w, OLD, (HANDLE)(next ? *next : now))) return FALSE;
    if (next) { InterlockedExchangePointer((PVOID *)next, (PVOID)mine); return TRUE; }
    return SetWindowLongPtrW(w, GWLP_WNDPROC, (LONG_PTR)mine) != 0;
}
static BOOL CALLBACK inner(HWND w, LPARAM x) { (void)x; stand_before(w, inner_proc); return TRUE; }

/* A taskbar that hides itself needs a line of the screen to come back by. */
static void leave_line(HWND w, RECT *r) {
    MONITORINFO i = { .cbSize = sizeof i };
    if (!GetMonitorInfoW(MonitorFromWindow(w, MONITOR_DEFAULTTONEAREST), &i)) return;
    APPBARDATA a = { .cbSize = sizeof a };
    if (!(SHAppBarMessage(ABM_GETSTATE, &a) & ABS_AUTOHIDE)) return;
    for (UINT edge = ABE_LEFT; edge <= ABE_BOTTOM; edge++) {
        APPBARDATA b = { .cbSize = sizeof b, .uEdge = edge, .rc = i.rcMonitor };
        if (!SHAppBarMessage(ABM_GETAUTOHIDEBAREX, &b)) continue;
        if (edge == ABE_LEFT) r->left += 2; else if (edge == ABE_TOP) r->top += 2; else if (edge == ABE_RIGHT) r->right -= 2; else r->bottom -= 2;
    }
}

static LRESULT CALLBACK frame_proc(HWND w, UINT m, WPARAM wp, LPARAM lp) {
    WNDPROC old = (WNDPROC)GetPropW(w, OLD);
    if (!old) return DefWindowProcW(w, m, wp, lp);
    switch (m) {
    case WM_NCCALCSIZE: {
        if (!wp) break;
        /* The frame stays at the sides and below. At the top, where the title bar was, Surge paints itself. */
        RECT *r = &((NCCALCSIZE_PARAMS *)lp)->rgrc[0];
        LONG top = r->top + (IsZoomed(w) ? over(w) : 0);
        LRESULT x = CallWindowProcW(old, w, m, wp, lp);
        r->top = top;
        if (IsZoomed(w)) leave_line(w, r);
        return x;
    }
    case WM_NCHITTEST: {
        LRESULT x = CallWindowProcW(old, w, m, wp, lp);
        /* The frame at the sides and below knows what to do. */
        if (x == HTLEFT || x == HTRIGHT || x == HTBOTTOM || x == HTBOTTOMLEFT || x == HTBOTTOMRIGHT || x == HTTOPLEFT || x == HTTOPRIGHT) return x;
        int z = zone(w, lp);
        return z ? z : HTCLIENT;
    }
    case WM_NCMOUSEMOVE: {
        int b = button_of(wp);
        TRACKMOUSEEVENT t = { .cbSize = sizeof t, .dwFlags = TME_LEAVE | TME_NONCLIENT, .hwndTrack = w };
        if (!b) { show_buttons(0); break; }
        TrackMouseEvent(&t);
        show_buttons(buttons == b + 3 && (GetKeyState(VK_LBUTTON) & 0x8000) ? b + 3 : b);
        return 0;
    }
    case WM_NCMOUSELEAVE: case WM_MOUSEMOVE: show_buttons(0); break;
    /* Windows would paint its own old buttons if it was asked to press them. */
    case WM_NCLBUTTONDOWN: case WM_NCLBUTTONDBLCLK: { int b = button_of(wp); if (!b) break; show_buttons(b + 3); return 0; }
    case WM_NCLBUTTONUP: {
        int b = button_of(wp);
        if (!b) break;
        BOOL press = buttons == b + 3;
        show_buttons(b == 3 && press ? 0 : b);
        if (press) PostMessageW(w, WM_SYSCOMMAND, b == 1 ? SC_MINIMIZE : b == 3 ? SC_CLOSE : IsZoomed(w) ? SC_RESTORE : SC_MAXIMIZE, lp);
        return 0;
    }
    case WM_SIZE: if (wp == SIZE_MINIMIZED) show_buttons(0); break;
    case WM_PARENTNOTIFY: if (LOWORD(wp) == WM_CREATE && lp) inner((HWND)lp, 0); break;
    case WM_NCDESTROY: show_buttons(0); leave(w, frame_proc, old); break;
    }
    return CallWindowProcW(old, w, m, wp, lp);
}

FN(jboolean, nDress)(ENV, jlong window) {
    (void)e; (void)c;
    HWND w = (HWND)(intptr_t)window;
    if (!IsWindow(w) || !stand_before(w, frame_proc)) return JNI_FALSE;
    show_buttons(0); /* the window before this one may have been closed with the mouse on a button */
    EnumChildWindows(w, inner, 0);
    /* Twice: Java measures the frame before Windows has applied the first one. */
    for (int i = 0; i < 2; i++) SetWindowPos(w, NULL, 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOOWNERZORDER);
    return JNI_TRUE;
}

FN(void, nTitleBar)(ENV, jlong window, jint top, jintArray holes, jintArray three) {
    (void)c;
    HWND w = (HWND)(intptr_t)window;
    jint h[4 * HOLES] = { 0 }, b[12] = { 0 };
    jsize n = (*e)->GetArrayLength(e, holes) / 4;
    if (n > HOLES) n = HOLES;
    (*e)->GetIntArrayRegion(e, holes, 0, n * 4, h);
    if ((*e)->GetArrayLength(e, three) >= 12) (*e)->GetIntArrayRegion(e, three, 0, 12, b);
    AcquireSRWLockExclusive(&lock);
    title.top = top;
    title.holes = n;
    for (int i = 0; i < n; i++) title.hole[i] = (RECT){ h[4 * i], h[4 * i + 1], h[4 * i + 2], h[4 * i + 3] };
    for (int i = 0; i < 3; i++) title.button[i] = (RECT){ b[4 * i], b[4 * i + 1], b[4 * i + 2], b[4 * i + 3] };
    ReleaseSRWLockExclusive(&lock);
    if (IsWindow(w)) EnumChildWindows(w, inner, 0);
}

FN(void, nFrameColor)(ENV, jlong window, jboolean dark) {
    (void)e; (void)c;
    BOOL d = dark;
    HWND w = (HWND)(intptr_t)window;
    /* 20, and 19 in the first years of Windows 10 */
    if (FAILED(DwmSetWindowAttribute(w, 20, &d, sizeof d))) DwmSetWindowAttribute(w, 19, &d, sizeof d);
}

FN(void, nToFront)(ENV, jlong window) {
    (void)e; (void)c;
    HWND w = (HWND)(intptr_t)window;
    if (IsIconic(w)) ShowWindow(w, SW_RESTORE);
    SetForegroundWindow(w);
}

FN(void, nTaskbar)(ENV, jlong window, jfloat share, jint state) {
    (void)e; (void)c;
    bar.window = (HWND)(intptr_t)window; bar.share = share; bar.state = state;
    if (listener) PostMessageW(listener, PAINT_BAR, 0, 0);
}

FN(void, nQuiet)(ENV, jlong window) {
    (void)e; (void)c;
    HWND w = (HWND)(intptr_t)window;
    BOOL seen = IsWindowVisible(w);
    /* The taskbar only looks again when a window comes back. */
    if (seen) ShowWindow(w, SW_HIDE);
    SetWindowLongPtrW(w, GWL_EXSTYLE, (GetWindowLongPtrW(w, GWL_EXSTYLE) | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE) & ~(LONG_PTR)WS_EX_APPWINDOW);
    if (seen) ShowWindow(w, SW_SHOWNOACTIVATE);
}
