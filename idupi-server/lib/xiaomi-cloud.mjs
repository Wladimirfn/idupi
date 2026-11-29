// Xiaomi cloud login and device scan for the PC-assisted account link
// (odd/tasks/xiaomi-home.md, T9).
//
// This is a Node port of the signed MIoT flow from:
//
//   Xiaomi-cloud-tokens-extractor v1.5.1
//   https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor
//
// MIT License
//
// Copyright (c) 2020 Piotr Machowski
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.
//
// The extractor's MIT notice also lives in idupi-server/docs/xiaomi-cloud.md.
//
// Nothing here persists a secret: the session (ssecurity, serviceToken) and the
// tokens/beaconkeys it reads live in the caller's memory and are wiped by
// lib/xiaomi-link-routes.mjs. No log line ever carries a token, a beaconkey, the
// login URL's query, an ssecurity, a serviceToken or an email; only states and
// counts are logged. `fetch` is injectable so tests never touch the network.
//
// Flows (verified against the research and the extractor):
//   - QR: GET /longPolling/loginUrl -> {qr, loginUrl, lp, timeout}; long-poll
//     `lp`; the result carries userId/ssecurity/location; follow `location` for
//     the serviceToken cookie.
//   - Signed RC4 call: nonce = b64(8 random bytes || u32be minutes);
//     signed_nonce = b64(SHA-256(b64d(ssecurity) || b64d(nonce)));
//     rc4_hash__ = b64(SHA-1("POST&<path>&<ordered k=v>&<signed_nonce>"));
//     every param RC4-encrypted (drop 1024 keystream bytes);
//     signature = b64(SHA-1("POST&<path>&<encrypted k=v>&<signed_nonce>"));
//     response body is RC4 ciphertext with the same key.
//   - Regions: cn -> api.io.mi.com/app; de, us, ru, tw, sg, in, i2 ->
//     <r>.api.io.mi.com/app.
//   - Devices: /v2/homeroom/gethome + /v2/user/get_device_cnt (shared homes) ->
//     /v2/home/home_device_list -> /v2/device/blt_get_beaconkey for `blt.` dids.

import { createHash, randomBytes } from "node:crypto";

/** Regions the extractor scans, in its order. */
export const XIAOMI_REGIONS = ["cn", "de", "us", "ru", "tw", "sg", "in", "i2"];

export const ACCOUNT_BASE = "https://account.xiaomi.com";
export const STS_CALLBACK = "https://sts.api.io.mi.com/sts";
export const RC4_DROP_BYTES = 1024;
export const QR_DEFAULT_TIMEOUT_MS = 120_000;
export const QR_POLL_INTERVAL_MS = 2_000;
// Every URL this module follows comes from a Xiaomi response body or header, so
// it is untrusted input: an account response could point anywhere (a loopback
// service, a cloud metadata endpoint). Only these hosts are ever fetched, and
// only over https.
export const XIAOMI_ALLOWED_HOSTS = [
    "account.xiaomi.com",
    "sts.api.io.mi.com",
    "api.io.mi.com",
];
export const XIAOMI_URL_REJECTED_MESSAGE =
    "Xiaomi devolvió un enlace no permitido.";
const XIAOMI_WILDCARD_SUFFIX = ".api.io.mi.com";

/** True when `url` is https and its host is one of the Xiaomi allowlist hosts. */
export function isXiaomiUrl(url) {
    if (typeof url !== "string" || url.length === 0) return false;
    let parsed;
    try {
        parsed = new URL(url);
    } catch {
        return false;
    }
    if (parsed.protocol !== "https:") return false;
    if (parsed.username || parsed.password) return false;
    const host = parsed.hostname.toLowerCase();
    if (XIAOMI_ALLOWED_HOSTS.includes(host)) return true;
    // `*.api.io.mi.com`: a single label only, so a suffix trick such as
    // `evil.api.io.mi.com.attacker.example` never passes.
    return host.endsWith(XIAOMI_WILDCARD_SUFFIX) &&
        host.length > XIAOMI_WILDCARD_SUFFIX.length &&
        !host.slice(0, -XIAOMI_WILDCARD_SUFFIX.length).includes(".");
}

/**
 * Resolves an untrusted response-derived URL against the allowlist. A relative
 * path is anchored to `base` (the account base by default); an absolute URL is
 * kept only when it passes. Anything else answers `null`, and callers turn that
 * into the fixed `XIAOMI_URL_REJECTED_MESSAGE` instead of a request.
 */
export function resolveXiaomiUrl(url, base = ACCOUNT_BASE) {
    if (typeof url !== "string" || url.length === 0) return null;
    // A path-absolute reference is anchored to the trusted base, never passed
    // through `new URL(url)` (which is what let `/x` or `//host` escape).
    if (url.startsWith("/") && !url.startsWith("//")) {
        try {
            const anchored = new URL(url, base).toString();
            return isXiaomiUrl(anchored) ? anchored : null;
        } catch {
            return null;
        }
    }
    return isXiaomiUrl(url) ? url : null;
}

/** The resolved URL or the fixed refusal; never echoes what was rejected. */
function requireXiaomiUrl(url, base) {
    const resolved = resolveXiaomiUrl(url, base);
    if (!resolved) throw cloudError(XIAOMI_URL_REJECTED_MESSAGE);
    return resolved;
}
// The QR image can be a data: URL (no fetch) or an https URL (fetched); both
// are read only to validate the challenge, the bytes are never logged.
const USER_AGENT = "idupi-android APP/com.xiaomi.mihome APPV/10.5.201";

/** Base URL of one region, matching the extractor's `get_api_url`. */
export function regionBaseUrl(region) {
    return "https://" + (region === "cn" ? "" : region + ".") + "api.io.mi.com/app";
}

/**
 * Nonce = base64(8 random bytes || u32 big-endian minutes since epoch).
 * `random` is injectable so the format is testable byte for byte.
 */
export function buildNonce(millis, random = randomBytes(8)) {
    if (!random || random.length !== 8) {
        throw new Error("nonce requires 8 random bytes");
    }
    const stamp = Buffer.alloc(4);
    stamp.writeUInt32BE(Math.floor(millis / 60_000) >>> 0, 0);
    return Buffer.concat([Buffer.from(random), stamp]).toString("base64");
}

function sha(base, algorithm) {
    return createHash(algorithm).update(base).digest();
}

/**
 * The password field of `serviceLoginAuth2` is the upper-case hex MD5 of the
 * password, exactly as the extractor sends it. It is computed in memory and
 * never stored or logged.
 */
export function md5Upper(value) {
    return createHash("md5").update(String(value), "utf8").digest("hex").toUpperCase();
}

/** signed_nonce = base64(SHA-256(b64d(ssecurity) || b64d(nonce))). */
export function signNonce(ssecurity, nonce) {
    const left = Buffer.from(String(ssecurity), "base64");
    const right = Buffer.from(String(nonce), "base64");
    return sha(Buffer.concat([left, right]), "sha256").toString("base64");
}

/**
 * RC4 with the extractor's keystream drop. Encryption and decryption are the
 * same operation; `drop` is exposed so a test can prove the drop matters.
 */
export function rc4(key, data, drop = RC4_DROP_BYTES) {
    const keyBytes = Buffer.from(key);
    if (keyBytes.length === 0) throw new Error("RC4 key must not be empty");
    const state = new Uint8Array(256);
    for (let i = 0; i < 256; i += 1) state[i] = i;
    let j = 0;
    for (let i = 0; i < 256; i += 1) {
        j = (j + state[i] + keyBytes[i % keyBytes.length]) & 0xff;
        const swap = state[i];
        state[i] = state[j];
        state[j] = swap;
    }
    const input = Buffer.from(data);
    const output = Buffer.alloc(input.length);
    let i = 0;
    j = 0;
    for (let position = 0; position < drop + input.length; position += 1) {
        i = (i + 1) & 0xff;
        j = (j + state[i]) & 0xff;
        const swap = state[i];
        state[i] = state[j];
        state[j] = swap;
        const keyByte = state[(state[i] + state[j]) & 0xff];
        if (position >= drop) {
            output[position - drop] = input[position - drop] ^ keyByte;
        }
    }
    return output;
}

/** One parameter encrypted with the signed nonce as the RC4 key. */
export function encryptParam(signedNonce, value) {
    return rc4(Buffer.from(String(signedNonce), "base64"), Buffer.from(String(value), "utf8")).toString("base64");
}

/** The serviceToken arrives base64 of the RC4 ciphertext; decrypt it. */
export function decryptParam(signedNonce, value) {
    return rc4(Buffer.from(String(signedNonce), "base64"), Buffer.from(String(value), "base64")).toString("utf8");
}

/**
 * `rc4_hash__` and `signature` share this concatenation: method, path, every
 * ordered `k=v`, then the signed nonce. The extractor strips `https://…com`
 * and `/app`, leaving `/v2/…` -- the caller passes the path already stripped.
 */
export function signRequest(method, path, params, signedNonce) {
    const parts = [String(method).toUpperCase(), path];
    for (const [name, value] of params) parts.push(`${name}=${value}`);
    parts.push(signedNonce);
    return sha(parts.join("&"), "sha1").toString("base64");
}

function cookieHeader(session) {
    return [
        `userId=${session.userId}`,
        `yetAnotherServiceToken=${session.serviceToken}`,
        `serviceToken=${session.serviceToken}`,
        "locale=en_GB",
        "timezone=GMT+02:00",
        "is_daylight=1",
        "dst_offset=3600000",
        "channel=MI_APP_STORE",
    ].join("; ");
}

/** Strips the extractor's JSON-prefix marker and parses the object. */
function parseAccountJson(text) {
    const body = String(text ?? "").replace("&&&START&&&", "").trim();
    if (!body) return null;
    try {
        const parsed = JSON.parse(body);
        return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : null;
    } catch {
        return null;
    }
}

/**
 * Every `name=value` of a Set-Cookie response, ignoring attributes. Node's
 * fetch exposes the raw list through getSetCookie(); older/plain Headers fall
 * back to the combined header value.
 */
function cookieValues(headers, name) {
    let list = [];
    if (typeof headers.getSetCookie === "function") {
        list = headers.getSetCookie();
    } else {
        const raw = headers.get("set-cookie");
        if (raw) list = [raw];
    }
    const values = [];
    for (const entry of list) {
        for (const part of String(entry).split(/,(?=\s*[A-Za-z0-9_-]+=)/)) {
            const pair = part.split(";")[0].trim();
            const eq = pair.indexOf("=");
            if (eq <= 0) continue;
            if (pair.slice(0, eq).trim() === name) values.push(pair.slice(eq + 1).trim());
        }
    }
    return values;
}

function withTimeout(promise, ms, code) {
    if (!Number.isFinite(ms) || ms <= 0) return promise;
    let timer = null;
    const timeout = new Promise((_, reject) => {
        timer = setTimeout(() => {
            const err = new Error("operación agotada");
            err.code = code || "TIMEOUT";
            reject(err);
        }, ms);
        if (typeof timer.unref === "function") timer.unref();
    });
    return Promise.race([promise, timeout]).finally(() => {
        if (timer) clearTimeout(timer);
    });
}

/**
 * Builds one cloud client bound to a `fetch` and a logger.
 *
 * @param {{
 *   fetch?: typeof fetch,
 *   log?: { info?: Function, warn?: Function },
 *   now?: () => number,
 *   random?: (n: number) => Buffer,
 *   pollIntervalMs?: number,
 *   requestTimeoutMs?: number,
 * }} [options]
 */
export function createXiaomiCloud({
    fetch = globalThis.fetch,
    log = console,
    now = () => Date.now(),
    random = randomBytes,
    pollIntervalMs = QR_POLL_INTERVAL_MS,
    requestTimeoutMs = 20_000,
} = {}) {
    if (typeof fetch !== "function") {
        throw new Error("fetch no está disponible");
    }

    // --- QR login ---------------------------------------------------------

    /**
     * Starts a QR session and answers `{ loginUrl, lp, timeout }`. The QR image
     * is validated only to prove the challenge is real; the URL is not logged.
     */
    async function startQrLogin() {
        const query = new URLSearchParams({
            _qrsize: "480",
            qs: "%3Fsid%3Dxiaomiio%26_json%3Dtrue",
            callback: STS_CALLBACK,
            _hasLogo: "false",
            sid: "xiaomiio",
            serviceParam: "",
            _locale: "en_GB",
            _dc: String(now()),
        });
        const url = `${ACCOUNT_BASE}/longPolling/loginUrl?${query.toString()}`;
        let response;
        try {
            response = await withTimeout(fetch(url, { method: "GET", headers: loginHeaders(), redirect: "follow" }), requestTimeoutMs);
        } catch {
            throw cloudError("Xiaomi no respondió al pedido del código QR.");
        }
        if (!response || response.status !== 200) {
            throw cloudError("Xiaomi no respondió al pedido del código QR.");
        }
        const json = parseAccountJson(await response.text());
        if (!json) throw cloudError("Xiaomi devolvió una respuesta inesperada.");
        if (typeof json.loginUrl !== "string" || typeof json.lp !== "string") {
            throw cloudError("Xiaomi no devolvió la sesión del código QR.");
        }
        // Both URLs are response-supplied: the owner is told to open `loginUrl`
        // and `lp` is long-polled, so both must be an allowlisted https URL.
        const loginUrl = requireXiaomiUrl(json.loginUrl);
        requireXiaomiUrl(json.lp);
        const timeout = Number.isFinite(Number(json.timeout)) ? Number(json.timeout) : QR_DEFAULT_TIMEOUT_MS;
        log?.info?.("[xiaomi] qr challenge_ready");
        return { loginUrl, lp: json.lp, timeout };
    }

    /**
     * Polls `lp` until the owner approves on the phone, the window expires or
     * Xiaomi rejects the session. Answers `{userId, ssecurity, serviceToken}`.
     */
    async function awaitQrLogin(challenge, { signal } = {}) {
        const lp = challenge && typeof challenge.lp === "string" ? challenge.lp : "";
        if (!lp) throw cloudError("Xiaomi no devolvió la sesión del código QR.");
        // `lp` comes from the loginUrl response: refuse it before the first hop.
        const lpUrl = requireXiaomiUrl(lp);
        const timeout = Number.isFinite(Number(challenge.timeout)) ? Number(challenge.timeout) : QR_DEFAULT_TIMEOUT_MS;
        const deadline = now() + timeout;
        log?.info?.("[xiaomi] qr waiting");

        while (now() < deadline) {
            if (signal?.aborted) throw cancelledError();
            let response = null;
            try {
                response = await withTimeout(
                    fetch(lpUrl, { method: "GET", headers: loginHeaders(), redirect: "follow" }),
                    Math.max(1_000, Math.min(requestTimeoutMs, deadline - now() || 1_000)),
                );
            } catch (err) {
                // A long-poll timeout is expected: keep waiting until the window
                // ends; any other error is also retried, never surfaced raw.
                response = null;
            }
            if (signal?.aborted) throw cancelledError();
            if (response && response.status === 200) {
                const json = parseAccountJson(await response.text());
                if (signal?.aborted) throw cancelledError();
                if (json && typeof json.location === "string") {
                    const ssecurity = typeof json.ssecurity === "string" ? json.ssecurity : "";
                    if (!ssecurity) {
                        const err = cloudError("El código QR venció. Genera uno nuevo.");
                        err.code = "TIMEOUT";
                        throw err;
                    }
                    const serviceToken = await followLocation(json.location, { signal });
                    if (!serviceToken) {
                        throw cloudError("No se pudo obtener el token de la sesión.");
                    }
                    const userId = json.userId != null ? String(json.userId) : "";
                    log?.info?.("[xiaomi] qr authorized");
                    return { userId, ssecurity, serviceToken };
                }
                if (json && json.code != null && Number(json.code) !== 0) {
                    const err = cloudError("El código QR venció. Genera uno nuevo.");
                    err.code = "TIMEOUT";
                    throw err;
                }
            }
            await sleep(Math.max(1, pollIntervalMs));
        }
        log?.info?.("[xiaomi] qr expired");
        const err = cloudError("El código QR venció. Genera uno nuevo.");
        err.code = "TIMEOUT";
        throw err;
    }

    /**
     * Follows the login `location` hop by hop so the Set-Cookie of every
     * redirect is seen: Node's fetch drops headers of intermediate hops, and
     * the serviceToken can be set on any of them. Answers the last value seen.
     * Every hop is checked against the allowlist, including redirect targets.
     */
    async function followLocation(location, { signal } = {}) {
        if (typeof location !== "string" || location.length === 0) return null;
        let target = requireXiaomiUrl(location);
        let serviceToken = null;
        for (let hop = 0; hop < 8 && target; hop += 1) {
            if (signal?.aborted) throw cancelledError();
            let response;
            try {
                response = await withTimeout(
                    fetch(target, { method: "GET", headers: loginHeaders(), redirect: "manual" }),
                    requestTimeoutMs,
                );
            } catch {
                return serviceToken;
            }
            if (!response) return serviceToken;
            const fromCookies = cookieValues(response.headers, "serviceToken");
            if (fromCookies.length > 0) serviceToken = fromCookies[fromCookies.length - 1];

            if (response.status >= 300 && response.status < 400) {
                const next = response.headers.get("location");
                target = next ? requireXiaomiUrl(next, target) : null;
                continue;
            }
            if (response.status >= 200 && response.status < 300) return serviceToken;
            return serviceToken;
        }
        return serviceToken;
    }

    // --- signed RC4 call --------------------------------------------------

    /**
     * One signed, encrypted POST. `path` is the route below `/app` (for example
     * `/v2/homeroom/gethome`); the signature uses exactly that path.
     */
    async function call(region, path, dataJson, session) {
        const nonce = buildNonce(now(), random(8));
        const signedNonce = signNonce(session.ssecurity, nonce);

        const plain = [];
        if (dataJson != null) plain.push(["data", dataJson]);
        const rc4Hash = signRequest("POST", path, plain, signedNonce);
        plain.push(["rc4_hash__", rc4Hash]);
        const encrypted = plain.map(([name, value]) => [name, encryptParam(signedNonce, value)]);
        const signature = signRequest("POST", path, encrypted, signedNonce);

        const query = new URLSearchParams();
        for (const [name, value] of encrypted) query.append(name, value);
        query.append("signature", signature);
        query.append("ssecurity", session.ssecurity);
        query.append("_nonce", nonce);

        let response;
        try {
            response = await withTimeout(
                fetch(`${regionBaseUrl(region)}${path}?${query.toString()}`, {
                    method: "POST",
                    headers: {
                        "Accept-Encoding": "identity",
                        "User-Agent": USER_AGENT,
                        "Content-Type": "application/x-www-form-urlencoded",
                        "x-xiaomi-protocal-flag-cli": "PROTOCAL-HTTP2",
                        "MIOT-ENCRYPT-ALGORITHM": "ENCRYPT-RC4",
                        Cookie: cookieHeader(session),
                    },
                    redirect: "manual",
                }),
                requestTimeoutMs,
            );
        } catch {
            throw cloudError("Xiaomi no respondió.");
        }
        if (response.status !== 200) {
            throw cloudError(`Xiaomi respondió ${response.status}.`);
        }
        let body;
        try {
            body = decryptParam(signedNonce, await response.text());
        } catch {
            throw cloudError("La respuesta de Xiaomi no se pudo descifrar.");
        }
        let json;
        try {
            json = JSON.parse(body);
        } catch {
            throw cloudError("La respuesta de Xiaomi no es válida.");
        }
        const code = json && json.code != null ? Number(json.code) : 0;
        if (code !== 0) {
            throw cloudError(`Xiaomi rechazó la petición (${code}).`);
        }
        const result = json && json.result;
        return result && typeof result === "object" ? result : {};
    }

    // --- region scan ------------------------------------------------------

    /**
     * Scans every region and answers `{devices, failedRegions}`. `onProgress`
     * fires once per region with `{region, index, total, devicesFound}`.
     */
    async function fetchAllDevices(session, { regions = XIAOMI_REGIONS, onProgress = () => {} } = {}) {
        const found = [];
        let failedRegions = 0;
        let lastFailure = null;

        for (let index = 0; index < regions.length; index += 1) {
            const region = regions[index];
            try {
                const homes = await homesForRegion(region, session);
                for (const home of homes) {
                    let devices = [];
                    try {
                        devices = await homeDevices(region, session, home);
                    } catch {
                        continue;
                    }
                    for (const device of devices) {
                        let beaconkey = null;
                        if (device.did.startsWith("blt.")) {
                            beaconkey = await beaconKeyOrNull(region, session, device.did);
                        }
                        found.push({ ...device, beaconkey });
                    }
                }
                log?.info?.(`[xiaomi] region=${region} devices=${found.length}`);
            } catch (err) {
                failedRegions += 1;
                lastFailure = err;
                log?.warn?.(`[xiaomi] region=${region} failed`);
            }
            onProgress({ region, index, total: regions.length, devicesFound: found.length });
        }

        if (found.length === 0 && failedRegions === regions.length) {
            throw lastFailure instanceof XiaomiCloudError
                ? lastFailure
                : cloudError("No se pudo consultar Xiaomi.");
        }
        return { devices: dedupeByDid(found), failedRegions };
    }

    async function homesForRegion(region, session) {
        const own = await call(region, "/v2/homeroom/gethome", JSON.stringify({
            fg: true,
            fetch_share: true,
            fetch_share_dev: true,
            limit: 300,
            app_ver: 7,
        }), session);
        const homes = [];
        for (const home of Array.isArray(own.homelist) ? own.homelist : []) {
            if (home && home.id != null) homes.push({ id: home.id, owner: session.userId, name: home.name ?? null });
        }
        let shared = {};
        try {
            shared = await call(region, "/v2/user/get_device_cnt", JSON.stringify({
                fetch_own: true,
                fetch_share: true,
            }), session);
        } catch {
            shared = {};
        }
        const family = shared && shared.share && Array.isArray(shared.share.share_family)
            ? shared.share.share_family
            : [];
        for (const home of family) {
            if (home && home.home_id != null && home.home_owner != null) {
                homes.push({ id: home.home_id, owner: home.home_owner, name: home.home_name ?? null });
            }
        }
        // Distinct by (owner, id), same rule as the Android port.
        const seen = new Set();
        return homes.filter((home) => {
            const key = `${home.owner}::${home.id}`;
            if (seen.has(key)) return false;
            seen.add(key);
            return true;
        });
    }

    async function homeDevices(region, session, home) {
        const owner = /^\d+$/.test(String(home.owner)) ? Number(home.owner) : home.owner;
        const id = /^\d+$/.test(String(home.id)) ? Number(home.id) : home.id;
        const result = await call(region, "/v2/home/home_device_list", JSON.stringify({
            home_owner: owner,
            home_id: id,
            limit: 200,
            get_split_device: true,
            support_smart_home: true,
        }), session);
        const list = Array.isArray(result.device_info) ? result.device_info : [];
        return list
            .filter((device) => device && device.did != null)
            .map((device) => ({
                did: String(device.did),
                name: device.name != null ? String(device.name) : "",
                model: device.model != null ? String(device.model) : "",
                mac: device.mac != null ? String(device.mac) : "",
                ip: device.localip != null ? String(device.localip) : "",
                token: device.token != null ? String(device.token) : "",
                beaconkey: null,
                home: home.name != null ? String(home.name) : String(home.id),
                region,
            }));
    }

    async function beaconKeyOrNull(region, session, did) {
        try {
            const result = await call(region, "/v2/device/blt_get_beaconkey", JSON.stringify({
                did,
                pdid: 1,
            }), session);
            return typeof result.beaconkey === "string" ? result.beaconkey : null;
        } catch {
            return null;
        }
    }

    // --- password login (engine B) ---------------------------------------

    /**
     * A name -> value jar for the login hops. Node's fetch keeps no cookies,
     * and the login chain needs exactly three: `ick` (seeded by the identity
     * page), `serviceToken` and `userId`. Values never leave this closure.
     */
    function createJar() {
        const values = new Map();
        return {
            set(name, value) {
                if (value) values.set(name, String(value));
            },
            get(name) {
                return values.get(name) ?? null;
            },
            absorb(response) {
                for (const name of ["ick", "serviceToken", "userId", "passToken", "cUserId"]) {
                    const seen = cookieValues(response.headers, name);
                    if (seen.length > 0) values.set(name, seen[seen.length - 1]);
                }
            },
            header(extra = "") {
                const parts = [];
                for (const [name, value] of values) parts.push(`${name}=${value}`);
                if (extra) parts.push(extra);
                return parts.join("; ");
            },
        };
    }

    async function loginFetch(url, init, label) {
        let response;
        try {
            response = await withTimeout(
                fetch(url, { ...init, redirect: init.redirect ?? "follow" }),
                requestTimeoutMs,
            );
        } catch {
            throw cloudError(`Xiaomi no respondió (${label}).`);
        }
        if (!response) throw cloudError(`Xiaomi no respondió (${label}).`);
        return response;
    }

    /** Reading a captcha only to hand it to the owner; it is never logged. */
    async function fetchCaptchaImage(url) {
        // `captchaUrl` is response-supplied: a relative path is anchored to the
        // account base and anything off the allowlist is never requested.
        const full = resolveXiaomiUrl(url);
        if (!full) return null;
        let response;
        try {
            response = await withTimeout(fetch(full, { method: "GET", headers: loginHeaders() }), requestTimeoutMs);
        } catch {
            return null;
        }
        if (!response || response.status !== 200) return null;
        let bytes;
        try {
            bytes = Buffer.from(await response.arrayBuffer());
        } catch {
            return null;
        }
        return bytes.length > 0 ? bytes.toString("base64") : null;
    }

    /**
     * The extractor's password route, ported step for step:
     *   serviceLogin (with the `userId` cookie) -> `_sign`;
     *   serviceLoginAuth2 with the upper-case MD5 `hash` (+ `captCode` on a
     *   captcha retry) -> `ssecurity` + `location`, or `notificationUrl` for
     *   the email-ticket 2FA, or `captchaUrl`;
     *   follow `location` for the serviceToken cookie.
     *
     * `onCaptcha(captchaUrl)` answers `{image, type}` for the owner or null to
     * give up; `onCode()` answers the email code or null. Both are required to
     * complete those challenges and neither answer is ever logged.
     */
    async function passwordLogin({ username, password, onCaptcha, onCode } = {}) {
        if (typeof username !== "string" || username.trim().length === 0) {
            throw cloudError("Falta el usuario de Xiaomi.");
        }
        if (typeof password !== "string" || password.length === 0) {
            throw cloudError("Falta la clave de Xiaomi.");
        }

        const jar = createJar();
        jar.set("userId", username.trim());
        jar.set("deviceId", random(6).toString("hex"));
        const baseHeader = { ...loginHeaders(), Cookie: jar.header() };

        // Step 1: the sign key (or an already-authorized session).
        const signUrl = `${ACCOUNT_BASE}/pass/serviceLogin?${new URLSearchParams({
            sid: "xiaomiio",
            _json: "true",
        }).toString()}`;
        const signResponse = await loginFetch(signUrl, { method: "GET", headers: baseHeader }, "serviceLogin");
        jar.absorb(signResponse);
        if (signResponse.status !== 200) throw cloudError("Xiaomi no respondió al inicio de sesión.");
        const signJson = parseAccountJson(await signResponse.text());
        if (!signJson) throw cloudError("Xiaomi devolvió una respuesta inesperada.");

        if (typeof signJson.ssecurity === "string" && typeof signJson.location === "string") {
            return finishPasswordResult(signJson, jar);
        }
        const sign = typeof signJson._sign === "string" ? signJson._sign : "";
        if (!sign) throw cloudError("No se pudo reconocer la cuenta. Revisa el correo o teléfono.");

        // Step 2: submit the hashed password.
        const fields = {
            sid: "xiaomiio",
            hash: md5Upper(password),
            callback: STS_CALLBACK,
            qs: "%3Fsid%3Dxiaomiio%26_json%3Dtrue",
            user: username.trim(),
            _sign: sign,
            _json: "true",
        };
        let authResponse = await postAuth2(fields, jar);

        if (!authResponse.json) throw cloudError("Xiaomi devolvió una respuesta inesperada.");
        let authJson = authResponse.json;

        if (typeof authJson.captchaUrl === "string" && authJson.captchaUrl.length > 0) {
            const code = typeof onCaptcha === "function" ? await onCaptcha(authJson.captchaUrl) : null;
            if (typeof code !== "string" || code.trim().length === 0) {
                throw cloudError("Xiaomi pidió un captcha y no se pudo resolver.");
            }
            authResponse = await postAuth2({ ...fields, captCode: code.trim() }, jar);
            authJson = authResponse.json;
            if (!authJson) throw cloudError("Xiaomi devolvió una respuesta inesperada.");
            if (Number(authJson.code) === 87001) {
                throw cloudError("El captcha no es correcto. Vuelve a intentarlo.");
            }
        }

        if (typeof authJson.ssecurity === "string" && authJson.ssecurity.length > 4) {
            return finishPasswordResult(authJson, jar);
        }

        if (typeof authJson.notificationUrl === "string" && authJson.notificationUrl.length > 0) {
            if (typeof onCode !== "function") {
                throw cloudError("Xiaomi pidió un código de verificación y no se pudo pedir.");
            }
            return emailTicketLogin(authJson.notificationUrl, jar, onCode);
        }

        throw cloudError("Xiaomi rechazó el inicio de sesión. Revisa el usuario y la clave.");
    }

    async function postAuth2(fields, jar) {
        const query = new URLSearchParams(fields);
        const response = await loginFetch(
            `${ACCOUNT_BASE}/pass/serviceLoginAuth2?${query.toString()}`,
            {
                method: "POST",
                headers: {
                    ...loginHeaders(),
                    Cookie: jar.header(),
                },
                redirect: "manual",
            },
            "serviceLoginAuth2",
        );
        jar.absorb(response);
        if (response.status !== 200) throw cloudError("Xiaomi no respondió al inicio de sesión.");
        return { json: parseAccountJson(await response.text()) };
    }

    async function finishPasswordResult(json, jar) {
        const ssecurity = String(json.ssecurity || "");
        if (ssecurity.length <= 4) throw cloudError("No se pudo obtener la sesión de Xiaomi.");
        const location = typeof json.location === "string" ? json.location : "";
        const serviceToken = await followLocationForLogin(location, jar);
        if (!serviceToken) throw cloudError("No se pudo obtener el token de la sesión.");
        return {
            userId: json.userId != null ? String(json.userId) : jar.get("userId") || "",
            ssecurity,
            serviceToken,
        };
    }

    /** Follows the login location hop by hop and keeps the jar up to date. */
    async function followLocationForLogin(location, jar) {
        if (typeof location !== "string" || location.length === 0) return null;
        // `location` is response-supplied: refuse it before the first hop, and
        // check every redirect target against the allowlist too.
        let target = requireXiaomiUrl(location);
        let serviceToken = jar.get("serviceToken");
        for (let hop = 0; hop < 8 && target; hop += 1) {
            const response = await loginFetch(
                target,
                { method: "GET", headers: { ...loginHeaders(), Cookie: jar.header() }, redirect: "manual" },
                "login redirect",
            );
            jar.absorb(response);
            const fromCookies = cookieValues(response.headers, "serviceToken");
            if (fromCookies.length > 0) serviceToken = fromCookies[fromCookies.length - 1];
            if (response.status >= 300 && response.status < 400) {
                const next = response.headers.get("location");
                target = next ? requireXiaomiUrl(next, target) : null;
                continue;
            }
            return serviceToken;
        }
        return serviceToken;
    }

    /**
     * The extractor's email-ticket 2FA: open `notificationUrl`, ask the identity
     * list, request the ticket, verify the code, then read `ssecurity` from
     * the `extension-pragma` header at the end of the chain and the
     * serviceToken from the STS redirect.
     */
    async function emailTicketLogin(notificationUrl, jar, onCode) {
        // `notificationUrl` is response-supplied: only its `context` is read, and
        // the URL itself is never fetched unless it passes the allowlist.
        let parsedNotification;
        try {
            parsedNotification = new URL(notificationUrl);
        } catch {
            throw cloudError("Xiaomi pidió una verificación que no se pudo abrir.");
        }
        const context = parsedNotification.searchParams.get("context") || "";
        const notificationTarget = requireXiaomiUrl(notificationUrl);
        const headers = { ...loginHeaders(), Cookie: jar.header() };

        await loginFetch(notificationTarget, { method: "GET", headers }, "2FA start").then((r) => jar.absorb(r));
        await loginFetch(
            `${ACCOUNT_BASE}/identity/list?${new URLSearchParams({ sid: "xiaomiio", context, _locale: "en_US" }).toString()}`,
            { method: "GET", headers: { ...loginHeaders(), Cookie: jar.header() } },
            "identity list",
        ).then((r) => jar.absorb(r));

        const sendQuery = new URLSearchParams({
            _dc: String(now()),
            sid: "xiaomiio",
            context,
            mask: "0",
            _locale: "en_US",
        });
        const sendBody = new URLSearchParams({
            retry: "0",
            icode: "",
            _json: "true",
            ick: jar.get("ick") || "",
        });
        await loginFetch(
            `${ACCOUNT_BASE}/identity/auth/sendEmailTicket?${sendQuery.toString()}`,
            {
                method: "POST",
                headers: {
                    ...loginHeaders(),
                    "Content-Type": "application/x-www-form-urlencoded",
                    Cookie: jar.header(),
                },
                body: sendBody.toString(),
            },
            "sendEmailTicket",
        ).then((r) => jar.absorb(r));

        const code = await onCode();
        if (typeof code !== "string" || code.trim().length === 0) {
            throw cloudError("Falta el código de verificación de Xiaomi.");
        }

        const verifyQuery = new URLSearchParams({
            _flag: "8",
            _json: "true",
            sid: "xiaomiio",
            context,
            mask: "0",
            _locale: "en_US",
        });
        const verifyBody = new URLSearchParams({
            _flag: "8",
            ticket: code.trim(),
            trust: "false",
            _json: "true",
            ick: jar.get("ick") || "",
        });
        const verified = await loginFetch(
            `${ACCOUNT_BASE}/identity/auth/verifyEmail?${verifyQuery.toString()}`,
            {
                method: "POST",
                headers: {
                    ...loginHeaders(),
                    "Content-Type": "application/x-www-form-urlencoded",
                    Cookie: jar.header(),
                },
                body: verifyBody.toString(),
            },
            "verifyEmail",
        );
        jar.absorb(verified);
        if (verified.status !== 200) throw cloudError("No se pudo verificar el código de Xiaomi.");

        let finish = null;
        try {
            const json = JSON.parse(String(await verified.clone().text()).replace("&&&START&&&", "").trim());
            if (json && typeof json.location === "string") {
                finish = resolveXiaomiUrl(json.location, ACCOUNT_BASE);
                if (!finish) throw cloudError(XIAOMI_URL_REJECTED_MESSAGE);
            }
        } catch (error) {
            if (error instanceof XiaomiCloudError) throw error;
            finish = null;
        }
        if (!finish) {
            const fromHeader = verified.headers.get("location");
            if (fromHeader) {
                const anchored = resolveXiaomiUrl(fromHeader, ACCOUNT_BASE);
                if (!anchored) throw cloudError(XIAOMI_URL_REJECTED_MESSAGE);
                finish = anchored;
            }
        }

        let endUrl = finish;
        if (finish && finish.includes("identity/result/check")) {
            const hop = await loginFetch(
                finish,
                { method: "GET", headers: { ...loginHeaders(), Cookie: jar.header() }, redirect: "manual" },
                "result check",
            );
            jar.absorb(hop);
            const next = hop.headers.get("location");
            endUrl = next ? requireXiaomiUrl(next, finish) : finish;
        }
        if (!endUrl) {
            throw cloudError("No se pudo completar la verificación de Xiaomi.");
        }

        const end = await loginFetch(
            requireXiaomiUrl(endUrl),
            { method: "GET", headers: { ...loginHeaders(), Cookie: jar.header() }, redirect: "manual" },
            "auth end",
        );
        jar.absorb(end);
        const pragma = end.headers.get("extension-pragma");
        let ssecurity = "";
        if (pragma) {
            try {
                const parsed = JSON.parse(pragma);
                if (parsed && typeof parsed.ssecurity === "string") ssecurity = parsed.ssecurity;
            } catch {
                ssecurity = "";
            }
        }
        if (!ssecurity) throw cloudError("La verificación de Xiaomi no devolvió la sesión.");

        let stsUrl = end.headers.get("location");
        if (!stsUrl) {
            const body = String(await end.text());
            const index = body.indexOf(STS_CALLBACK);
            if (index >= 0) {
                const close = body.indexOf('"', index);
                stsUrl = body.slice(index, close === -1 ? index + 300 : close);
            }
        }
        if (!stsUrl) throw cloudError("No se pudo completar la sesión de Xiaomi.");
        // `stsUrl` comes from a header or body slice: refuse an off-allowlist
        // target before the STS request rather than following it.
        stsUrl = requireXiaomiUrl(stsUrl);

        const sts = await loginFetch(
            stsUrl,
            { method: "GET", headers: { ...loginHeaders(), Cookie: jar.header() }, redirect: "follow" },
            "sts",
        );
        jar.absorb(sts);
        const serviceToken = jar.get("serviceToken");
        if (!serviceToken) throw cloudError("No se pudo obtener el token de la sesión.");
        return {
            userId: jar.get("userId") || "",
            ssecurity,
            serviceToken,
        };
    }

    return {
        startQrLogin,
        awaitQrLogin,
        fetchAllDevices,
        fetchCaptchaImage,
        passwordLogin,
    };
}

/** A cloud failure that never carries a credential in its message. */
export class XiaomiCloudError extends Error {
    constructor(message) {
        super(message);
        this.name = "XiaomiCloudError";
        this.code = "CLOUD";
    }
}

function cloudError(message) {
    return new XiaomiCloudError(message);
}

/** A run whose signal aborted: typed so the routes report a cancel, not a fault. */
function cancelledError() {
    const err = new XiaomiCloudError("vinculación cancelada");
    err.code = "CANCELLED";
    return err;
}

function loginHeaders() {
    return {
        "User-Agent": USER_AGENT,
        "Content-Type": "application/x-www-form-urlencoded",
    };
}

function dedupeByDid(devices) {
    const seen = new Map();
    for (const device of devices) {
        if (!seen.has(device.did)) seen.set(device.did, device);
    }
    return [...seen.values()];
}

function sleep(ms) {
    return new Promise((resolve) => {
        const timer = setTimeout(resolve, ms);
        if (typeof timer.unref === "function") timer.unref();
    });
}
