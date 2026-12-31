/*
 * Surge.exe: starts Surge with the Java that comes with it, in this very process.
 * If Surge is running already, that one gets the link or the file, and this one is done.
 */
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <stdio.h>
#include <stdlib.h>
#include <wchar.h>
#include <jni.h>

#define LISTENER L"SurgeListener" /* see surgewin.c */
#define WORDS 0x53555247
#define MANY 400

static wchar_t dir[MAX_PATH * 4], base[MAX_PATH * 4];
static JavaVMOption opt[32];
static int opts;

static int say(const wchar_t *t) { MessageBoxW(NULL, t, L"Surge", MB_ICONERROR | MB_SETFOREGROUND); return 1; }

/* Java reads its options in the code page of the program, which is UTF-8 (surge.manifest). */
static void add(const wchar_t *f, ...) {
    static wchar_t w[1 << 16];
    va_list a; va_start(a, f); _vsnwprintf(w, (1 << 16) - 1, f, a); va_end(a);
    int n = WideCharToMultiByte(CP_ACP, 0, w, -1, NULL, 0, NULL, NULL);
    char *s = malloc(n);
    WideCharToMultiByte(CP_ACP, 0, w, -1, s, n, NULL, NULL);
    opt[opts].optionString = s; opt[opts++].extraInfo = NULL;
}

/* 0: Surge isn't running, this one starts. 1: the running one took the words (or has ended, if it was asked to). -1: neither. */
static int hand_over(const wchar_t *words, BOOL quit) {
    HANDLE mine = CreateMutexW(NULL, FALSE, L"Local\\Surge.Running");
    ULONGLONG until = GetTickCount64() + 60000;
    BOOL asked = FALSE;
    do {
        DWORD r = mine ? WaitForSingleObject(mine, 0) : WAIT_OBJECT_0;
        if (r == WAIT_OBJECT_0 || r == WAIT_ABANDONED) return quit ? 1 : 0; /* and stays ours until this program ends */
        HWND w = asked ? NULL : FindWindowW(LISTENER, NULL);
        if (w) {
            DWORD id = 0; DWORD_PTR taken = 0;
            GetWindowThreadProcessId(w, &id);
            AllowSetForegroundWindow(id);
            COPYDATASTRUCT d = { WORDS, (DWORD)(wcslen(words) * sizeof *words), (void *)words };
            if (SendMessageTimeoutW(w, WM_COPYDATA, 0, (LPARAM)&d, SMTO_NORMAL, 15000, &taken) && taken) { if (!quit) return 1; asked = TRUE; }
        }
        /* It is just starting, or just closing. */
        Sleep(100);
    } while (GetTickCount64() < until);
    return -1;
}

static int by_name(const void *a, const void *b) { return wcscmp(a, b); }

static int run(int n, wchar_t **words) {
    wchar_t p[MAX_PATH * 4 + 64];
    _snwprintf(p, MAX_PATH * 4 + 60, L"%ls\\runtime\\bin", dir);
    SetDllDirectoryW(p);
    _snwprintf(p, MAX_PATH * 4 + 60, L"%ls\\runtime\\bin\\server\\jvm.dll", dir);
    HMODULE m = LoadLibraryExW(p, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    jint (JNICALL *create)(JavaVM **, void **, void *) = m ? (void *)GetProcAddress(m, "JNI_CreateJavaVM") : NULL;
    if (!create) return say(L"A part of Surge is missing. Installing Surge again puts it back; your downloads and settings stay.");

    static wchar_t path[1 << 16];
    wcscpy(path, L"-Djava.class.path=");
    size_t at = wcslen(path);
    WIN32_FIND_DATAW f;
    _snwprintf(p, MAX_PATH * 4 + 60, L"%ls\\app\\*.jar", dir);
    /* Always in the same order: the quick-start file below only fits that one. */
    static wchar_t names[200][160];
    int jars = 0;
    HANDLE h = FindFirstFileW(p, &f);
    if (h != INVALID_HANDLE_VALUE) {
        do { if (wcslen(f.cFileName) < 160) wcscpy(names[jars++], f.cFileName); } while (jars < 200 && FindNextFileW(h, &f));
        FindClose(h);
    }
    qsort(names, jars, sizeof *names, by_name);
    for (int i = 0; i < jars && at < 60000; i++) at += _snwprintf(path + at, (1 << 16) - at - 1, L"%ls%ls\\app\\%ls", i ? L";" : L"", dir, names[i]);
    add(L"%ls", path);
    add(L"-Dsurge.exe=%ls\\Surge.exe", dir);
    add(L"-Dsurge.native=%ls\\native", dir);
    add(L"-Dsurge.tools=%ls\\tools", dir);
    add(L"-Dskiko.library.path=%ls\\native", dir);
    if (*base) {
        add(L"-XX:ErrorFile=%ls\\data\\crash\\hs_err_%%p.log", base);
    }
    /* Surge draws with Skia. Java's own Direct3D is never needed, and can stop the window from ever opening again. */
    add(L"-Dsun.java2d.d3d=false");
    /* While the window is resized, its picture is painted together with it, instead of being stretched until the next one is ready. */
    add(L"-Dskiko.rendering.windows.direct3DSynchronousLiveResize=true");
    add(L"-Djava.net.useSystemProxies=true");
    add(L"-Dsun.net.http.allowRestrictedHeaders=true");
    add(L"-Xmx1g"); add(L"-Xss1m");
    /* Memory that isn't used goes back to Windows. */
    add(L"-XX:+UseG1GC"); add(L"-XX:G1PeriodicGCInterval=120000"); add(L"-XX:MinHeapFreeRatio=10"); add(L"-XX:MaxHeapFreeRatio=30");
    /* What Java works out about Surge's own parts at every start was put into this file when Surge was built. Without it, or if
       it doesn't fit, everything works too, only slower. tools/windows_package.sh makes it; SURGE_JAVA is for writing its list. */
    _snwprintf(p, MAX_PATH * 4 + 60, L"%ls\\runtime\\bin\\server\\surge.jsa", dir);
    const wchar_t *more = _wgetenv(L"SURGE_JAVA");
    if (more && *more) add(L"%ls", more);
    else if (GetFileAttributesW(p) != INVALID_FILE_ATTRIBUTES) add(L"-XX:SharedArchiveFile=%ls", p);

    JavaVM *vm; JNIEnv *e;
    JavaVMInitArgs a = { JNI_VERSION_10, opts, opt, JNI_FALSE };
    if (create(&vm, (void **)&e, &a) != JNI_OK) return say(L"Surge could not be started. Starting the computer again, or installing Surge again, usually helps. Your downloads and settings stay.");
    jclass c = (*e)->FindClass(e, "com/surge/dm/MainKt");
    jmethodID main = c ? (*e)->GetStaticMethodID(e, c, "main", "([Ljava/lang/String;)V") : NULL;
    jclass s = main ? (*e)->FindClass(e, "java/lang/String") : NULL;
    jobjectArray w = s ? (*e)->NewObjectArray(e, n, s, NULL) : NULL;
    if (!w) return say(L"A part of Surge is missing. Installing Surge again puts it back; your downloads and settings stay.");
    for (int i = 0; i < n; i++) (*e)->SetObjectArrayElement(e, w, i, (*e)->NewString(e, (const jchar *)words[i], (jsize)wcslen(words[i])));
    (*e)->CallStaticVoidMethod(e, c, main, w);
    BOOL bad = (*e)->ExceptionCheck(e);
    if (bad) {
        (*e)->ExceptionDescribe(e);
        say(L"Surge could not be started. Installing Surge again usually helps; your downloads and settings stay.");
        ExitProcess(1);
    }
    (*vm)->DestroyJavaVM(vm); /* returns when Surge has ended */
    return 0;
}

int WINAPI wWinMain(HINSTANCE h, HINSTANCE before, LPWSTR line, int show) {
    (void)h; (void)before; (void)line; (void)show;
    GetModuleFileNameW(NULL, dir, MAX_PATH * 4 - 1);
    wchar_t *cut = wcsrchr(dir, L'\\');
    if (cut) *cut = 0;

    int n = 0;
    wchar_t **v = CommandLineToArgvW(GetCommandLineW(), &n), *words[MANY];
    int k = 0; size_t len = 1; BOOL quit = FALSE;
    for (int i = 1; v && i < n && k < MANY; i++) {
        wchar_t *w = v[i];
        /* "a.torrent" typed where it lies: the running Surge is somewhere else. */
        if (*w && *w != L'-' && GetFileAttributesW(w) != INVALID_FILE_ATTRIBUTES) {
            wchar_t *full = malloc(sizeof(wchar_t) * 32768);
            DWORD got = full ? GetFullPathNameW(w, 32768, full, NULL) : 0;
            if (got && got < 32768) w = full;
        }
        if (!wcscmp(w, L"--quit")) quit = TRUE;
        words[k++] = w; len += wcslen(w) + 1;
    }
    wchar_t *all = calloc(len + 1, sizeof *all);
    if (!all) return 1;
    for (int i = 0; i < k; i++) { if (i) wcscat(all, L"\n"); wcscat(all, words[i]); }

    int r = hand_over(all, quit);
    if (r > 0) return 0;
    if (r < 0) return quit ? 1 : say(L"Surge is still closing, or doesn't answer. Please try again in a moment.");

    PWSTR local = NULL;
    if (SUCCEEDED(SHGetKnownFolderPath(&FOLDERID_LocalAppData, 0, NULL, &local))) {
        _snwprintf(base, MAX_PATH * 4 - 40, L"%ls\\Surge", local);
        wchar_t p[MAX_PATH * 4 + 16];
        CreateDirectoryW(base, NULL);
        static const wchar_t *const sub[] = { L"data", L"data\\crash", L"cache" };
        for (int i = 0; i < 3; i++) { _snwprintf(p, MAX_PATH * 4 + 15, L"%ls\\%ls", base, sub[i]); CreateDirectoryW(p, NULL); }
    }
    CoTaskMemFree(local);
    /* Not in the folder of a .torrent that was opened: that one couldn't be deleted meanwhile. */
    SetCurrentDirectoryW(dir);
    return run(k, words);
}
