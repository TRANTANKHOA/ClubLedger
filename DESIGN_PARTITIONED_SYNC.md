# Partitioned Sync Protocol — Design Note

Status: proposal (2026-12-13). Addresses the documented residual of CL-06:
the membership registry closes every *cross-club* attack, but **within** a
club every member device still full-state re-syncs the whole tree, so rules
cannot enforce role-scoped writes (approval-only status transitions, true
ledger immutability) without breaking legitimate sync.

## Problem

`pushAllLocalToCloud()` writes users, teams, budgets, ledger, payments, and
attendances from **every** device. If rules required ADMIN role for ledger
writes or APPROVED-status transitions, a member's device re-pushing state
that *includes* the treasurer's approvals would be denied — sync breaks.

Root cause: the sync protocol has no notion of *who is allowed to originate*
a record; every device is a full mirror.

## Design

**1. Writer-scoped collections.** Split the tree by originating authority:

```
clubs/{clubId}/
  submissions/{docId}     # member-writable: PENDING payments/attendances by
                          # the member's own clubUserId (rule: field must
                          # match the registry mapping's clubUserId)
  treasury/{docId}        # admin-writable: budgets, invoices, ledger,
                          # approvals (any status field), user-role changes
  roster/{uid}            # self-service profile fields; role immutable to owner
```

**2. Append-only member writes.** `submissions` docs are create-only for
members (status stays PENDING; updates denied — corrections go through
disputes or captain rejection). Admins move them to `treasury` (or flip a
status field there) after review. Rules can then enforce immutability where
it matters because member devices no longer rewrite treasury docs.

**3. Server-side role source.** The registry (`members/{uid}`) gains
`role` as the authoritative cloud copy (owner-changeable only — already
enforced). Rules check `get(...members/$(request.auth.uid)).data.role`
instead of trusting doc payloads.

**4. Directed sync.** Replace the full-tree push with:
- members push **their own** submissions only (`clubUserId` match);
- admins push treasury collections + pull everything (as today);
- all devices keep the existing snapshot listeners for reads.

**5. Migration.** One-time migration in the app: on first sync after
upgrade, the device with the owner uid splits existing docs into the new
collections; other devices follow via listeners. Rules accept the legacy
paths read-only for one version window.

## Cost / risks

- Sync-manager rewrite (the largest piece; `CloudSyncAdapter` contract
  grows a `pushRole` notion) and a rules revision + new probe battery.
- Offline conflicts become trickier: two admins editing treasury docs
  concurrently need last-write-wins (acceptable — audit log records both).
- The registry `role` becomes load-bearing; role changes must sync to it.

## Why now (and why not yet)

Nothing in the current threat model forces it: channels are invite-gated,
records are delete-proof, and forgeries require club membership (a trusted
person). The payoff is enforcement of the README's "immutable audit trail"
promise against *insiders*. Recommended trigger: before onboarding any club
whose treasurer wants cryptographic-grade internal integrity — or the first
field report of an in-club forgery.
