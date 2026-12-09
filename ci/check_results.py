#!/usr/bin/env python3
import json, sys, urllib.request
r = json.load(urllib.request.urlopen("http://127.0.0.1:8787/results", timeout=10))
bad = []
print("polls:", r["polls"])
for rid in r["expected"]:
    a = r["answers"].get(rid)
    print(rid, a if a is None else {k: v for k, v in a.items() if k != "body"})
    if a is None: bad.append(rid + ": no answer"); continue
    if rid == "badpin":
        if a.get("status") != 401: bad.append("wrong PIN was not refused")
        continue
    if not a.get("success") or (a.get("status") or 0) >= 500: bad.append("%s: %s" % (rid, a))
if r["polls"] < 2: bad.append("the app did not keep polling")
if bad: print("FAILED:\n" + "\n".join(bad)); sys.exit(1)
print("ALL GOOD")
