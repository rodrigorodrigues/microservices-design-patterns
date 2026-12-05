"""Enable Swagger behind the gateway for one Spring service: drop the springdoc exclusion, honour X-Forwarded-Prefix.
Usage: python3 swagger-env.py <deployment>   (edits ~/k8s-files/deployment-<name>.yml; prints a JSON patch file path)"""
import json
import os
import re
import shutil
import subprocess
import sys

import yaml

name = sys.argv[1]
p = os.path.expanduser(f"~/k8s-files/deployment-{name}.yml")
b = os.path.expanduser(f"~/k8s-files/backup-deployment-{name}-swagger.yml")
if not os.path.exists(b):
    shutil.copy(p, b)
t = open(p).read()
t = re.sub(r"^ +- name: SPRING_AUTOCONFIGURE_EXCLUDE_0\n +value: org\.springdoc\.core\.configuration\.SpringDocConfiguration[^\n]*\n", "", t, flags=re.M)
if "SERVER_FORWARD_HEADERS_STRATEGY" not in t:
    m = re.search(r"^( +)- name: SERVER_PORT\n", t, re.M) or re.search(r"^( +)env:\n", t, re.M)
    ind = m.group(1) if "SERVER_PORT" in m.group(0) else m.group(1) + "  "
    pos = m.start() if "SERVER_PORT" in m.group(0) else m.end()
    t = t[:pos] + (f"{ind}# Swagger behind the Istio gateway (/swagger/...): build links with X-Forwarded-Prefix/-Proto.\n"
                   f"{ind}- name: SERVER_FORWARD_HEADERS_STRATEGY\n{ind}  value: framework\n") + t[pos:]
open(p, "w").write(t)
dep = [d for d in yaml.safe_load_all(t) if d and d.get("kind") == "Deployment"][0]
env = {e["name"]: e.get("value") for e in dep["spec"]["template"]["spec"]["containers"][0]["env"]}
assert "SPRING_AUTOCONFIGURE_EXCLUDE_0" not in env and env.get("SERVER_FORWARD_HEADERS_STRATEGY") == "framework"
print(f"{name}: file updated (springdoc exclusion removed, forward headers = framework)")
