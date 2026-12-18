#!/usr/bin/env python3
"""Partitioned-sync rules probes (batch-08, PS-x) vs the Firestore emulator.

Forged alg:none JWTs carry the sub claim (the emulator maps request.auth.uid
from sub; user_id alone leaves uid null — banked batch-03 lesson).
"""
import base64, json, urllib.request, urllib.error, sys

BASE = "http://127.0.0.1:8288/v1/projects/clubledger-demo/databases/(default)/documents"
CLUB = "psclub"

def jwt(sub):
    h = base64.urlsafe_b64encode(b'{"alg":"none","typ":"JWT"}').rstrip(b'=').decode()
    p = base64.urlsafe_b64encode(json.dumps({"sub": sub, "user_id": sub}).encode()).rstrip(b'=').decode()
    return f"{h}.{p}."

OWNER = jwt("owner-1")
ADMIN = jwt("admin-1")     # registry role ADMIN
MEMBER = jwt("member-1")   # registry role MEMBER
OUTSIDER = jwt("outsider-9")

def req(method, path, token, body=None):
    url = f"{BASE}/{path}"
    data = json.dumps(body).encode() if body else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Authorization", f"Bearer {token}")
    if data:
        r.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(r) as resp:
            return resp.status, ""
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:160]

def fields(d):
    out = {}
    for k, v in d.items():
        if isinstance(v, bool): out[k] = {"booleanValue": v}
        elif isinstance(v, int): out[k] = {"integerValue": str(v)}
        elif isinstance(v, float): out[k] = {"doubleValue": v}
        else: out[k] = {"stringValue": v}
    return {"fields": out}

# --- seed: club + registry (OWNER bearer is admin bypass) ---
print(req("PATCH", f"clubs/{CLUB}?currentDocument.exists=false", OWNER,
          fields({"clubId": CLUB, "ownerUid": "owner-1", "joinCode": "PSCODE-99", "lastSyncedAt": 1}))[0],
      "seed club")
# registry is self-service: each identity registers itself vouching the code
print(req("PATCH", f"clubs/{CLUB}/members/admin-1", ADMIN,
          fields({"clubUserId": 1, "role": "ADMIN", "vouchedJoinCode": "PSCODE-99", "joinedAt": 1}))[0],
      "seed admin registry (self)")
print(req("PATCH", f"clubs/{CLUB}/members/member-1", MEMBER,
          fields({"clubUserId": 2, "role": "MEMBER", "vouchedJoinCode": "PSCODE-99", "joinedAt": 1}))[0],
      "seed member registry (self)")

results = []
def probe(pid, desc, method, path, token, body, want):
    code, err = req(method, path, token, body)
    ok = (code in (200, 204)) if want == "allow" else (code in (401, 403))
    results.append((pid, ok))
    print(f"{'PASS' if ok else 'FAIL'}  {pid}: {desc} -> {code} ({want}) {err[:80]}")

C = f"clubs/{CLUB}"

# member submissions: create-only, own clubUserId, still-pending
probe("PS-1", "member creates own PENDING payment submission", "PATCH",
      f"{C}/submissions/payment-1", MEMBER,
      fields({"kind": "payment", "clubUserId": 2, "status": "PENDING", "amount": 60.0}), "allow")
probe("PS-2", "member forges a teammate's clubUserId", "PATCH",
      f"{C}/submissions/payment-2", MEMBER,
      fields({"kind": "payment", "clubUserId": 3, "status": "PENDING"}), "deny")
probe("PS-3", "member submits an already-APPROVED payment", "PATCH",
      f"{C}/submissions/payment-3", MEMBER,
      fields({"kind": "payment", "clubUserId": 2, "status": "APPROVED"}), "deny")
probe("PS-4", "member edits own submission after the fact", "PATCH",
      f"{C}/submissions/payment-1", MEMBER,
      fields({"kind": "payment", "clubUserId": 2, "status": "PENDING", "amount": 600.0}), "deny")
probe("PS-5", "member writes treasury (forged approval)", "PATCH",
      f"{C}/treasury/payment-1", MEMBER,
      fields({"kind": "payment", "clubUserId": 2, "status": "APPROVED"}), "deny")
probe("PS-6", "admin writes treasury (review result)", "PATCH",
      f"{C}/treasury/payment-1", ADMIN,
      fields({"kind": "payment", "clubUserId": 2, "status": "APPROVED"}), "allow")
probe("PS-7", "member writes legacy payments path", "PATCH",
      f"{C}/payments/99", MEMBER,
      fields({"userId": 2, "amount": 60.0, "paymentDate": 1, "paymentMethod": "CASH", "status": "PENDING"}), "deny")
probe("PS-8", "admin writes legacy path (migration)", "PATCH",
      f"{C}/payments/99", ADMIN,
      fields({"userId": 2, "amount": 60.0, "paymentDate": 1, "paymentMethod": "CASH", "status": "PENDING"}), "allow")
probe("PS-9", "member reads submissions + treasury", "GET",
      f"{C}/submissions/payment-1", MEMBER, None, "allow")
probe("PS-9b", "member reads treasury doc", "GET",
      f"{C}/treasury/payment-1", MEMBER, None, "allow")
probe("PS-10", "signed-in non-member writes submissions", "PATCH",
      f"{C}/submissions/payment-x", OUTSIDER,
      fields({"kind": "payment", "clubUserId": 2, "status": "PENDING"}), "deny")
probe("PS-11", "member opens a dispute (kind dispute, OPEN)", "PATCH",
      f"{C}/submissions/dispute-1", MEMBER,
      fields({"kind": "dispute", "clubUserId": 2, "status": "OPEN"}), "allow")
probe("PS-11b", "member submits a pre-RESOLVED dispute", "PATCH",
      f"{C}/submissions/dispute-2", MEMBER,
      fields({"kind": "dispute", "clubUserId": 2, "status": "RESOLVED_CREDITED"}), "deny")
probe("PS-12", "owner deletes a submission", "DELETE",
      f"{C}/submissions/payment-1", OWNER, None, "deny")
probe("PS-13", "admin updates a submission (review move)", "PATCH",
      f"{C}/submissions/payment-1", ADMIN,
      fields({"kind": "payment", "clubUserId": 2, "status": "APPROVED"}), "allow")
probe("PS-14", "member submits unknown kind", "PATCH",
      f"{C}/subutions/x".replace("subutions", "submissions"), MEMBER,
      fields({"kind": "ledger", "clubUserId": 2, "status": "PENDING"}), "deny")

failed = [p for p, ok in results if not ok]
print(f"\n{len(results) - len(failed)}/{len(results)} probes pass")
sys.exit(1 if failed else 0)
