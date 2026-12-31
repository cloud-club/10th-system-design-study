#!/usr/bin/env python3
"""NCP API v2 caller. usage: ncp.py <action> [key=value ...]"""
import base64, hashlib, hmac, json, os, ssl, sys, time, urllib.parse, urllib.request
import certifi
CTX = ssl.create_default_context(cafile=certifi.where())

def load_env(path=".env"):
    for line in open(path):
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            os.environ.setdefault(k, v)

load_env()
AK, SK = os.environ["NCLOUD_ACCESS_KEY"], os.environ["NCLOUD_SECRET_KEY"]
REGION = os.environ.get("NCLOUD_REGION", "KR")
HOST = "https://ncloud.apigw.ntruss.com"

def call(action, params=None, path="/vmysql/v2"):
    q = {"regionCode": REGION, "responseFormatType": "json", **(params or {})}
    uri = f"{path}/{action}?{urllib.parse.urlencode(q, doseq=True)}"
    ts = str(int(time.time() * 1000))
    msg = f"GET {uri}\n{ts}\n{AK}"
    sig = base64.b64encode(hmac.new(SK.encode(), msg.encode(), hashlib.sha256).digest()).decode()
    req = urllib.request.Request(HOST + uri, headers={
        "x-ncp-apigw-timestamp": ts, "x-ncp-iam-access-key": AK, "x-ncp-apigw-signature-v2": sig})
    try:
        with urllib.request.urlopen(req, context=CTX) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as e:
        return {"httpError": e.code, "body": e.read().decode()}

if __name__ == "__main__":
    action, *kv = sys.argv[1:]
    params = {}
    for p in kv:
        k, v = p.split("=", 1)
        params.setdefault(k, []).append(v)
    print(json.dumps(call(action, params), indent=2, ensure_ascii=False))
