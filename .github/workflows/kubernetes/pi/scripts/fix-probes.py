"""Replace initialDelaySeconds-based probes with a startupProbe, for one Deployment, live and in its ~/k8s-files manifest.

Usage: python3 fix-probes.py <namespace> <deployment> <startup-budget-seconds> [--apply] [--no-node1] [--avoid=n1,n2]

  - startupProbe: same check as the readiness probe, every 10 s, allowed <budget> seconds before the pod is restarted
  - readiness/liveness: the existing checks without initialDelaySeconds, timeoutSeconds 3
  - --no-node1: also keep the pods off node1 (1.8 GB node, too small for a second JVM during a rolling update)
  - --avoid=n1,n2: keep the pods off these nodes instead (e.g. node1,node5 for JVM images that should not be pulled onto flash)
Without --apply it only prints what would change.
"""
import copy
import glob
import json
import os
import re
import subprocess
import sys

ns, name, budget = sys.argv[1], sys.argv[2], int(sys.argv[3])
apply = "--apply" in sys.argv
avoid = next((a.split("=", 1)[1].split(",") for a in sys.argv if a.startswith("--avoid=")), ["node1"] if "--no-node1" in sys.argv else [])

dep = json.loads(subprocess.check_output(["kubectl", "-n", ns, "get", "deploy", name, "-o", "json"]))
pod = dep["spec"]["template"]["spec"]
c = pod["containers"][0]
ready, live = c.get("readinessProbe"), c.get("livenessProbe")
check = ready or live
if not check or "httpGet" not in check:
    sys.exit(f"{name}: no httpGet probe to copy, skipping")


def strip(probe, period):
    p = copy.deepcopy(probe)
    p.pop("initialDelaySeconds", None)
    p["timeoutSeconds"] = max(p.get("timeoutSeconds", 1), 3)
    p["periodSeconds"] = period
    return p


startup = {"httpGet": copy.deepcopy(check["httpGet"]), "periodSeconds": 10,
           "failureThreshold": max(6, budget // 10), "timeoutSeconds": 3}
patch = [{"op": "add", "path": "/spec/template/spec/containers/0/startupProbe", "value": startup}]
if ready:
    patch.append({"op": "replace", "path": "/spec/template/spec/containers/0/readinessProbe", "value": strip(ready, 5)})
if live:
    patch.append({"op": "replace", "path": "/spec/template/spec/containers/0/livenessProbe", "value": strip(live, 10)})
if avoid and not pod.get("affinity", {}).get("nodeAffinity"):
    patch.append({"op": "add", "path": "/spec/template/spec/affinity", "value": {"nodeAffinity": {
        "requiredDuringSchedulingIgnoredDuringExecution": {"nodeSelectorTerms": [
            {"matchExpressions": [{"key": "kubernetes.io/hostname", "operator": "NotIn", "values": avoid}]}]}}}})

print(f"{ns}/{name}: startupProbe {startup['httpGet'].get('path')}:{startup['httpGet'].get('port')} "
      f"budget {startup['failureThreshold'] * 10}s; readiness/liveness without initial delay"
      + (f"; not on {','.join(avoid)}" if any(o["path"].endswith("/affinity") for o in patch) else ""))

# Manifest file: text edit so comments survive. Drop "initialDelaySeconds: N" (N >= 120) inside the probes and add a
# startupProbe block before the first probe of the container.
files = [f for f in glob.glob(os.path.expanduser("~/k8s-files/*.y*ml"))
         if not os.path.basename(f).startswith("backup-")
         and re.search(rf"^kind: *Deployment", open(f).read(), re.M)
         and re.search(rf"^  name: *{re.escape(name)}\s*$", open(f).read(), re.M)]
file_note = "no manifest file found"
new_text = None
if files:
    f = files[0]
    t = open(f).read()
    if "startupProbe:" in t:
        file_note = f"{f}: already has a startupProbe, left as is"
    else:
        m = re.search(r"^( +)(livenessProbe|readinessProbe):\n", t, re.M)
        if not m:
            file_note = f"{f}: no probe block found, left as is"
        else:
            ind = m.group(1)
            hg = startup["httpGet"]
            block = (f"{ind}# Startup budget {startup['failureThreshold'] * 10}s; replaces initialDelaySeconds on the probes below,\n"
                     f"{ind}# which made every restart take ~17 min to become ready.\n"
                     f"{ind}startupProbe:\n{ind}  httpGet:\n"
                     + (f"{ind}    scheme: {hg['scheme']}\n" if hg.get("scheme") else "")
                     + f"{ind}    path: {hg.get('path', '/')}\n{ind}    port: {hg['port']}\n"
                     f"{ind}  periodSeconds: 10\n{ind}  failureThreshold: {startup['failureThreshold']}\n{ind}  timeoutSeconds: 3\n")
            t2 = t[:m.start()] + block + t[m.start():]
            t2, n = re.subn(r"^ +initialDelaySeconds: *(\d{3,})\n", lambda mm: "" if int(mm.group(1)) >= 120 else mm.group(0), t2, flags=re.M)
            new_text = t2
            file_note = f"{f}: add startupProbe, remove {n} long initialDelaySeconds line(s)"
print("   file:", file_note)

if not apply:
    print("   (dry run)")
    sys.exit(0)

subprocess.check_call(["kubectl", "-n", ns, "patch", "deploy", name, "--type=json", "-p", json.dumps(patch)],
                      stdout=subprocess.DEVNULL)
if new_text is not None:
    f = files[0]
    backup = os.path.join(os.path.dirname(f), "backup-" + os.path.basename(f))
    if not os.path.exists(backup):
        open(backup, "w").write(open(f).read())
    open(f, "w").write(new_text)
print("   applied")
