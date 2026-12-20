#!/usr/bin/env python3
"""Send one message to every number in a text file, through the phone gateway.

  python send_bulk.py http://192.168.1.50:8080 YOUR_API_KEY customers.txt "Habari! Duka letu lina punguzo leo."

customers.txt: one phone number per line (blank lines and lines starting with # are ignored).
Needs only Python 3 - no extra packages.
"""
import json, sys, time, urllib.request

if len(sys.argv) != 5:
    sys.exit(__doc__)
base, key, path, text = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3], sys.argv[4]

numbers = [l.strip() for l in open(path, encoding="utf-8")
           if l.strip() and not l.startswith("#")]

def call(method, endpoint, body=None):
    req = urllib.request.Request(
        base + endpoint, method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=15) as r:
        return json.load(r)

print(call("POST", "/bulk", {"numbers": numbers, "message": text, "delay_seconds": 3}))
while True:
    s = call("GET", "/status")
    print(s["queued"], "queued,", s["counts"])
    if s["queued"] == 0 and not s["counts"].get("sending") and not s["counts"].get("queued"):
        break
    time.sleep(5)
failed = [m for m in call("GET", "/messages?limit=500")["messages"] if m["status"] == "failed"]
print("Done.", len(failed), "failed")
for m in failed:
    print(" ", m["to"], m["error"])
