"""Give one Deployment its own ServiceAccount (and keep Envoy RBAC stats for dry-run policies), live and in its file.

Usage: python3 own-sa.py <deployment> [--apply]
"""
import glob
import json
import os
import re
import shutil
import subprocess
import sys

import yaml

name = sys.argv[1]
apply = "--apply" in sys.argv
STATS = '{"proxyStatsMatcher":{"inclusionRegexps":[".*rbac.*"]}}'   # keeps rbac shadow_allowed/shadow_denied stats

live = json.loads(subprocess.check_output(["kubectl", "-n", "default", "get", "deploy", name, "-o", "json"]))
tpl = live["spec"]["template"]
ann = tpl["metadata"].get("annotations") or {}
patch = [{"op": "add", "path": "/spec/template/spec/serviceAccountName", "value": name}]
if "proxy.istio.io/config" in ann:
    print(f"{name}: already has proxy.istio.io/config, leaving it ({ann['proxy.istio.io/config']})")
else:
    if not ann:
        patch.append({"op": "add", "path": "/spec/template/metadata/annotations", "value": {}})
    patch.append({"op": "add", "path": "/spec/template/metadata/annotations/proxy.istio.io~1config", "value": STATS})

files = [f for f in glob.glob(os.path.expanduser("~/k8s-files/*.y*ml"))
         if not os.path.basename(f).startswith("backup-")
         and re.search(r"^kind: *Deployment", open(f).read(), re.M)
         and re.search(rf"^  name: *{re.escape(name)}\s*$", open(f).read(), re.M)]
new_text, note = None, "no manifest file"
if files:
    f = files[0]
    text = open(f).read()
    docs = text.split("\n---\n")
    i = next(k for k, d in enumerate(docs) if re.search(r"^kind: *Deployment", d, re.M))
    doc = docs[i]
    if re.search(r"^ +serviceAccountName:", doc, re.M):
        note = f"{os.path.basename(f)}: already has serviceAccountName"
    else:
        m = re.search(r"^( +)containers:\n", doc, re.M)
        ind = m.group(1)
        doc = doc[:m.start()] + f"{ind}serviceAccountName: {name}   # own mesh identity (Istio AuthorizationPolicies)\n" + doc[m.start():]
        if "proxy.istio.io/config" not in doc and "proxy.istio.io/config" not in ann:
            mt = re.search(r"^(  template:\n)(    metadata:\n)", doc, re.M)
            if mt:
                ma = re.search(r"^      annotations:\n", doc[mt.end():], re.M)
                line = f"        proxy.istio.io/config: '{STATS}'   # keep Envoy RBAC stats (dry-run policies)\n"
                if ma and doc[mt.end():].find("      annotations:\n") == ma.start() and ma.start() < doc[mt.end():].find("    spec:"):
                    pos = mt.end() + ma.end()
                    doc = doc[:pos] + line + doc[pos:]
                else:
                    pos = mt.end()
                    doc = doc[:pos] + "      annotations:\n" + line + doc[pos:]
        docs[i] = doc
        new_text = "\n---\n".join(docs)
        parsed = [d for d in yaml.safe_load_all(new_text) if d and d.get("kind") == "Deployment"][0]
        assert parsed["spec"]["template"]["spec"]["serviceAccountName"] == name
        note = f"{os.path.basename(f)}: + serviceAccountName" + (
            ", + stats annotation" if (parsed["spec"]["template"]["metadata"].get("annotations") or {}).get("proxy.istio.io/config") else "")
print(f"{name}: sa -> {name}; file: {note}")
if not apply:
    print("   (dry run)"); sys.exit(0)
subprocess.check_call(["kubectl", "-n", "default", "patch", "deploy", name, "--type=json", "-p", json.dumps(patch)],
                      stdout=subprocess.DEVNULL)
if new_text:
    backup = os.path.join(os.path.dirname(files[0]), "backup-" + os.path.basename(files[0]))
    if not os.path.exists(backup):
        shutil.copy(files[0], backup)
    open(files[0], "w").write(new_text)
print("   applied")
