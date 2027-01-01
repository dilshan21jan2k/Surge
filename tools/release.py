#!/usr/bin/env python3
"""Publishes a version of Surge.

    tools/release.py windows 1.0.6 SurgeSetup-1.0.6.exe
    tools/release.py android 1.0.28 Surge-1.0.28.apk

This usually runs on GitHub: the finished file waits in the branch "upload-windows" or "upload-android", and "Publish a version" under Actions
(.github/workflows/publish.yml) publishes it when somebody who may do that presses the button.
Needs the GitHub program "gh", signed in. Every release carries the newest file of both systems, so that the links to
"releases/latest/download/..." always work, and updates.json, which Surge reads once a day. What is new comes from
CHANGELOG.md. With --files FOLDER nothing is published: the files are only written there.
"""
import argparse, hashlib, json, pathlib, re, shutil, subprocess, sys, tempfile, time

REPO = "dilshan21jan2k/Surge"
NAMES = {"windows": "SurgeSetup.exe", "android": "Surge.apk"}
HERE = pathlib.Path(__file__).resolve().parent.parent


def news(system, version):
    """The points under "## Windows 1.0.6"."""
    text = (HERE / "CHANGELOG.md").read_text(encoding="utf-8")
    part = re.search(r"^## %s %s\n(.*?)(?=^## |\Z)" % (system.capitalize(), re.escape(version)), text, re.M | re.S)
    if not part:
        sys.exit(f"CHANGELOG.md doesn't say what is new in {system.capitalize()} {version}")
    return [line[2:].strip() for line in part[1].splitlines() if line.startswith("- ")]


def gh(*args, **more):
    return subprocess.run(["gh", *args, "--repo", REPO], check=True, text=True, **more)


def releases():
    return json.loads(gh("release", "list", "--json", "tagName,isLatest", capture_output=True).stdout)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("system", choices=NAMES)
    p.add_argument("version")
    p.add_argument("file", type=pathlib.Path)
    p.add_argument("--files", type=pathlib.Path)
    a = p.parse_args()
    if not re.fullmatch(r"\d+(\.\d+){1,3}", a.version):
        sys.exit("The version has to look like 1.0.6")
    tag, notes = f"{a.system}-{a.version}", news(a.system, a.version)

    work = a.files or pathlib.Path(tempfile.mkdtemp())
    work.mkdir(parents=True, exist_ok=True)
    known = {}
    if not a.files:
        old = releases()
        if any(r["tagName"] == tag for r in old):
            sys.exit(f"{tag} is published already")
        if any(r["isLatest"] for r in old):
            gh("release", "download", "--pattern", "*", "--dir", str(work))  # the newest one
            known = json.loads((work / "updates.json").read_text(encoding="utf-8"))
    for system, name in NAMES.items():  # nothing damaged is carried along
        if system != a.system and system in known:
            if hashlib.sha256((work / name).read_bytes()).hexdigest() != known[system]["sha256"]:
                sys.exit(f"{name} of the last release isn't what updates.json says")

    shutil.copyfile(a.file, work / NAMES[a.system])
    body = a.file.read_bytes()
    known[a.system] = {
        "version": a.version, "url": f"https://github.com/{REPO}/releases/download/{tag}/{NAMES[a.system]}",
        "size": len(body), "sha256": hashlib.sha256(body).hexdigest(), "notes": notes,
    }
    (work / "updates.json").write_text(json.dumps(known, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    text = "\n".join(f"- {n}" for n in notes) + "\n\n| File | Version | SHA-256 |\n|---|---|---|\n"
    text += "".join(f"| {NAMES[s]} | {known[s]['version']} | `{known[s]['sha256']}` |\n" for s in NAMES if s in known)
    (work / "notes.md").write_text(text, encoding="utf-8")
    if a.files:
        return print(f"Written to {work}")
    # First hidden, then all at once: nobody meets a release without its files.
    files = [str(work / NAMES[s]) for s in NAMES if s in known] + [str(work / "updates.json")]
    gh("release", "create", tag, *files, "--draft", "--title", f"Surge {a.version} for {a.system.capitalize()}", "--notes-file", str(work / "notes.md"))
    gh("release", "edit", tag, "--draft=false", "--latest")
    # The next one carries this one's file along, so it has to find it.
    for _ in range(30):
        if any(r["tagName"] == tag and r["isLatest"] for r in releases()):
            break
        time.sleep(2)
    else:
        sys.exit(f"{tag} is published, but GitHub doesn't show it as the newest one yet")
    print(f"https://github.com/{REPO}/releases/tag/{tag}")


if __name__ == "__main__":
    main()
