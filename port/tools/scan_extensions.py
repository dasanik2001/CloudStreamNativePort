"""Classify CloudStream extension modules by how tied they are to Android.

Usage: python3 -I port/tools/scan_extensions.py <project_root> <survey_dir>
"""
import json
import os
import re
import sys
from collections import Counter

upstream, survey = sys.argv[1], sys.argv[2]

# Fully qualified names of top-level declarations in upstream's KMP `library` module.
# Anything under com.lagradost.* that is NOT here must come from the Android-only `app`.
lib_fqns = set()
lib_pkgs = set()
decl = re.compile(r"^(?:(?:public|internal|private|protected|open|abstract|sealed|data|enum|annotation|inline|value|expect|actual|suspend|const|tailrec|operator|infix|override|lateinit)\s+)*(?:class|object|interface|fun|val|var|typealias)\s+(?:<[^>]*>\s*)?(?:[\w.<>, ?*]+\.)?(\w+)", re.M)
for root, _, files in os.walk(os.path.join(upstream, "library", "src")):
    for f in files:
        if not f.endswith(".kt"):
            continue
        src = open(os.path.join(root, f), encoding="utf-8", errors="replace").read()
        m = re.search(r"^package\s+([\w.]+)", src, re.M)
        if not m:
            continue
        pkg = m.group(1)
        lib_pkgs.add(pkg)
        for name in decl.findall(src):
            lib_fqns.add(f"{pkg}.{name}")

imp = re.compile(r"^import\s+([\w.]+)(?:\.\*)?", re.M)

results = []
for repo in sorted(os.listdir(survey)):
    rdir = os.path.join(survey, repo)
    if not os.path.isdir(rdir):
        continue
    for mod in sorted(os.listdir(rdir)):
        mdir = os.path.join(rdir, mod)
        if not os.path.isfile(os.path.join(mdir, "build.gradle.kts")) or mod == "buildSrc":
            continue
        android, androidx, app_only, kt = Counter(), Counter(), Counter(), 0
        app_other = set(); ctx_outside_entry = False
        resources = False
        gradle = open(os.path.join(mdir, "build.gradle.kts"), encoding="utf-8", errors="replace").read()
        if re.search(r"requiresResources\s*=\s*true", gradle):
            resources = True
        for root, _, files in os.walk(mdir):
            for f in files:
                if not f.endswith(".kt"):
                    continue
                kt += 1
                src = open(os.path.join(root, f), encoding="utf-8", errors="replace").read()
                is_entry = re.search(r":\s*(?:Plugin|BasePlugin)\(\)", src) is not None
                if "import android.content.Context" in src and not is_entry:
                    ctx_outside_entry = True
                for name in imp.findall(src):
                    if name.startswith("android."):
                        android[name] += 1
                    elif name.startswith("androidx."):
                        androidx[name] += 1
                    elif name.startswith("com.lagradost.") and not name.startswith("com.lagradost.nicehttp"):
                        n = name.rstrip(".")
                        parts = n.split(".")
                        prefixes = [".".join(parts[:i]) for i in range(len(parts), 0, -1)]
                        if n in lib_pkgs or any(x in lib_fqns for x in prefixes):
                            continue
                        app_only[n] += 1
                        if n != "com.lagradost.cloudstream3.plugins.Plugin" and not n.startswith("com.lagradost.cloudstream3.plugins.CloudstreamPlugin"):
                            app_other.add(n)
        if kt == 0:
            continue
        non_ctx_android = [k for k in android if k not in ("android.content.Context", "android.annotation.SuppressLint")]
        if not (android or androidx or app_only or resources):
            tier = "A: pure library"
        elif not non_ctx_android and not androidx and not app_other and not resources and not ctx_outside_entry:
            tier = "A2: entry point only"
        else:
            ui = any(k.startswith(("android.view", "android.widget", "androidx.appcompat", "androidx.fragment", "androidx.recyclerview", "androidx.preference", "androidx.core.content.res")) for k in list(android) + list(androidx)) or resources
            tier = "C: Android UI" if ui else "B: Android APIs"
        results.append({
            "repo": repo, "module": mod, "kt": kt, "tier": tier, "resources": resources,
            "android": sorted(android), "androidx": sorted(androidx), "app_only": sorted(app_only), "app_other": sorted(app_other), "non_ctx_android": sorted(non_ctx_android),
        })

json.dump(results, open(os.path.join(survey, "..", "ext_scan.json"), "w"), indent=1)

print(f"library declarations indexed: {len(lib_fqns)}")
by_repo = {}
for r in results:
    by_repo.setdefault(r["repo"], Counter())[r["tier"]] += 1
tot = Counter(r["tier"] for r in results)
for repo, c in by_repo.items():
    print(f"{repo:45} " + "  ".join(f"{t.split(':')[0]}={c.get(t,0)}" for t in ["A: pure library", "A2: entry point only", "B: Android APIs", "C: Android UI"]) + f"  (total {sum(c.values())})")
print("ALL".ljust(45), "  ".join(f"{t}={tot.get(t,0)}" for t in sorted(tot)), f"(total {len(results)})")

for key in ("non_ctx_android", "androidx", "app_other"):
    c = Counter()
    for r in results:
        for n in r[key]:
            c[n] += 1
    print(f"\nTop {key} imports (modules using each):")
    for n, k in c.most_common(15):
        print(f"  {k:3}  {n}")
