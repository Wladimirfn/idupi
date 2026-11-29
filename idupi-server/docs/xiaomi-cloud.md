# Xiaomi account link (PC-assisted)

Source: [`lib/xiaomi-cloud.mjs`](../lib/xiaomi-cloud.mjs) (login + scan),
[`lib/xiaomi-link-routes.mjs`](../lib/xiaomi-link-routes.mjs) (HTTP contract),
CLI in [`bin/idupi-phone.mjs`](../bin/idupi-phone.mjs). Task:
[`odd/tasks/xiaomi-home.md`](../../odd/tasks/xiaomi-home.md) T9.

The PC runs the extractor's QR flow natively, hands the `loginUrl` to the phone,
long-polls Xiaomi, scans the eight regions and keeps the device list **only in
memory** (10 min TTL). The phone claims it once over the authenticated API and
imports it into its encrypted stores; the server then wipes it.

## Third-party notice

The login, request signing, RC4 parameter encryption and token extraction flows
in `lib/xiaomi-cloud.mjs` are a Node port of:

    Xiaomi-cloud-tokens-extractor v1.5.1
    https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor

MIT License

Copyright (c) 2020 Piotr Machowski

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## Routes

All behind the bearer token, exactly as the T9 contract states. One link is
active at a time; a new one cancels the old.

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/v1/xiaomi/link` | Start a link: `201 {linkId, loginUrl, expiresAt}` |
| GET | `/api/v1/xiaomi/link/active` | The active link (`loginUrl` + status fields) or `404` |
| GET | `/api/v1/xiaomi/link/{id}` | `{linkId, state, regionsDone, regionsTotal, deviceCount, error?}` |
| POST | `/api/v1/xiaomi/link/{id}/claim` | `200 {devices:[{did, name, model, mac, ip, token, beaconkey, home, region}]}` once; afterwards `410`; `409` while not ready |
| DELETE | `/api/v1/xiaomi/link/{id}` | Cancel: `204`, then the link is gone |

`state` is one of `waiting`, `scanning`, `ready`, `failed`, `expired`, `claimed`.
The status answer never carries the `loginUrl`; only `POST /link` and
`GET /link/active` do, because the phone has to open it.

## Never persisted, never logged

The session (`ssecurity`, `serviceToken`), the device tokens, the beaconkeys and
the QR `loginUrl` query live only in the server process's memory and are wiped
on claim, expiry and cancel. Nothing is written to disk. Log lines carry only
states, link ids and counts (`[xiaomi] link ready id=… devices=N`,
`[xiaomi] region=cn devices=N`); tokens, beaconkeys, MACs, emails, ssecurity,
serviceToken and the login URL query are never logged.

## Phone handoff

The PC has no generic push channel to the phone (deliveries and the calendar are
polled by the app), so the app polls `GET /api/v1/xiaomi/link/active` to learn
that a link started and to read its `loginUrl`. The agent route (`idupi-phone
xiaomi link`) also prints the URL, which the bubble answer relays to the owner.

## CLI

    idupi-phone xiaomi link      # start, print the URL, poll until ready/failed
    idupi-phone xiaomi status    # the link in flight (--json for the raw shape)

Neither command prints a token, a beaconkey or a secret.

## Tests

    node --test idupi-server/test/xiaomi-cloud.test.mjs \
                idupi-server/test/xiaomi-link-routes.test.mjs

The cloud suite pins the research's signed-nonce vector, the RC4 drop-1024 round
trip, the QR success/timeout flow and the region scan (shared homes, missing
beaconkey, a dead region). The routes suite pins the full lifecycle: start,
active, status, claim once, `410`, cancel, expiry, the auth requirement and the
"no secrets in the log" rule.
