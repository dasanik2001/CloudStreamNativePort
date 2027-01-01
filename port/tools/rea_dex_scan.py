"""Bytecode-level Android dependency scan of built .cs3 extensions, using REA.

For each .cs3: extract every classes*.dex, run `rea inspect-file-strings --detail complete`,
and classify the type descriptors it finds.

Usage: python3 -I rea_dex_scan.py <library-jvm.jar> <dir with repo subdirs of .cs3> <out.json>
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import zipfile
from collections import Counter

lib_jar, root, out_path = sys.argv[1:4]

with zipfile.ZipFile(lib_jar) as z:
    lib_types = {"L" + n[:-6] + ";" for n in z.namelist() if n.endswith(".class")}

DESC = re.compile(r"L(?:android|androidx|com/lagradost)/[\w/$]+;")
results = []
for repo in sorted(os.listdir(root)):
    rdir = os.path.join(root, repo)
    if not os.path.isdir(rdir):
        continue
    for name in sorted(os.listdir(rdir)):
        if not name.endswith(".cs3"):
            continue
        path = os.path.join(rdir, name)
        rec = {"repo": repo, "file": name, "evidence_ids": [], "dex_sha256": []}
        try:
            with zipfile.ZipFile(path) as z:
                manifest = json.loads(z.read("manifest.json"))
                dex_names = sorted(n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n))
                rec["manifest"] = manifest
                descs = set()
                with tempfile.TemporaryDirectory() as tmp:
                    for dn in dex_names:
                        dp = os.path.join(tmp, dn)
                        open(dp, "wb").write(z.read(dn))
                        proc = subprocess.run(
                            ["rea", "inspect-file-strings", dp, "--detail", "complete", "--json"],
                            capture_output=True, text=True, timeout=300,
                        )
                        if proc.returncode != 0:
                            raise RuntimeError(f"rea failed on {dn}: {proc.stderr[:300]}")
                        ev = json.loads(proc.stdout)
                        rec["evidence_ids"].append(ev["evidence_id"])
                        rec["dex_sha256"].append(ev["subject"]["identity"]["sha256"])
                        for s in ev["normalized_result"]["strings"]:
                            descs.update(DESC.findall(s["value"]))
        except Exception as e:  # noqa: BLE001
            rec["error"] = str(e)
            results.append(rec)
            continue

        android = sorted(d for d in descs if d.startswith(("Landroid/", "Landroidx/")))
        lagra = sorted(d for d in descs if d.startswith("Lcom/lagradost/"))
        # Types the plugin defines itself don't count; anything else under com.lagradost that
        # isn't in library must come from the Android-only app module.
        app_only = sorted(d for d in lagra if d not in lib_types and not d.startswith("Lcom/lagradost/nicehttp/"))
        uses_plugin = "Lcom/lagradost/cloudstream3/plugins/Plugin;" in descs
        rec.update(android=android, app_only=app_only, uses_android_plugin=uses_plugin,
                   requires_resources=bool(manifest.get("requiresResources")))
        results.append(rec)

json.dump(results, open(out_path, "w"), indent=1)

TRIVIAL = {"Landroid/content/Context;", "Landroid/util/Log;", "Landroid/util/Base64;", "Landroid/net/Uri;",
           "Landroid/annotation/SuppressLint;", "Landroidx/annotation/Keep;", "Landroidx/annotation/RequiresApi;"}
SHIM_APP = {"Lcom/lagradost/cloudstream3/plugins/Plugin;"}
WEB = ("Landroid/webkit/", "Lcom/lagradost/cloudstream3/network/CloudflareKiller", "Landroid/os/Handler;", "Landroid/os/Looper;")
UI = ("Landroid/view/", "Landroid/widget/", "Landroid/app/", "Landroidx/appcompat/", "Landroidx/fragment/",
      "Landroidx/recyclerview/", "Landroidx/preference/", "Landroid/content/res/", "Landroid/graphics/")

def tier(r):
    if "error" in r:
        return "error"
    deps = set(r["android"]) | set(r["app_only"])
    if r["requires_resources"] or any(d.startswith(UI) for d in deps):
        return "D: Android UI/resources"
    if any(d.startswith(WEB) for d in deps):
        return "C: WebView/Cloudflare"
    if deps - TRIVIAL - SHIM_APP:
        return "B2: other Android/app APIs"
    if deps:
        return "B: shim only (Plugin/Context/Log/Base64/Uri)"
    return "A: no Android"

c = Counter(tier(r) for r in results)
print(f"scanned {len(results)} .cs3, {sum(len(r.get('evidence_ids', [])) for r in results)} DEX files via REA")
for k in sorted(c):
    print(f"  {c[k]:3}  {k}")
print(f"  uses Android Plugin base: {sum(r.get('uses_android_plugin', False) for r in results)}")
b2 = Counter()
for r in results:
    if tier(r) == "B2: other Android/app APIs":
        for d in set(r["android"]) | set(r["app_only"]):
            if d not in TRIVIAL | SHIM_APP:
                b2[d] += 1
print("B2 blockers:")
for d, n in b2.most_common(15):
    print(f"  {n:3}  {d}")
for r in results:
    if "error" in r:
        print("error:", r["repo"], r["file"], r["error"][:200])
