# Helpers for the Istio traffic lab (namespace mesh-lab). Source it: . ~/mesh-lab.sh
# dist N [curl args...]  - send N requests from the in-mesh client, count which version answered (and errors)
dist() { n=$1; shift; kubectl -n mesh-lab exec client -c client -- sh -c "for i in \$(seq $n); do curl -s -m 5 -o /tmp/b -w \"%{http_code}\" $* http://whoami/ ; echo \" \$(grep -m1 ^Name: /tmp/b 2>/dev/null)\"; done" | sort | uniq -c; }
# load [fortio load args...] - fortio load test against whoami, prints status codes and latency percentiles
load() { kubectl -n mesh-lab exec deploy/fortio -c fortio -- fortio load -quiet "$@" http://whoami/ 2>&1 | grep -E "^Code|^# target|All done|Sockets used|^# Range|Aggregated Function Time"; }
# loadp PATH [fortio load args...] - same as load, for a path on whoami (e.g. "/?wait=2s", "/health")
loadp() { p=$1; shift; kubectl -n mesh-lab exec deploy/fortio -c fortio -- fortio load -quiet "$@" "http://whoami$p" 2>&1 | grep -E "^Code|^# target|Sockets used|Aggregated Function Time"; }
