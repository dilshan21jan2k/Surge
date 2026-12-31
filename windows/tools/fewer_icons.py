"""Leaves only the icons Surge uses in the big library of icons. fewer_icons.py FOLDER_WITH_JARS"""
import pathlib, re, sys, zipfile
folder = pathlib.Path(sys.argv[1])
jars = sorted(folder.glob("*.jar"))
big = [j for j in jars if "material-icons-extended" in j.name]
name = re.compile(rb"androidx/compose/material/icons/[A-Za-z0-9_/$]+")
used = set()
for j in jars:
    if j in big: continue
    with zipfile.ZipFile(j) as z:
        for n in z.namelist():
            if n.endswith(".class"): used.update(m.decode() for m in name.findall(z.read(n)))
for j in big:
    kept = 0
    with zipfile.ZipFile(j) as z, zipfile.ZipFile(j.with_suffix(".new"), "w", zipfile.ZIP_DEFLATED) as out:
        for i in z.infolist():
            if i.filename.endswith(".class") and i.filename[:-6] not in used: continue
            if i.filename.endswith(".class"): kept += 1
            out.writestr(i, z.read(i.filename), zipfile.ZIP_DEFLATED)
    if kept < 20: sys.exit("too few icons found, something is wrong")
    j.with_suffix(".new").replace(j)
    print(kept, "icons kept")
