// Tests for the PC-side Xiaomi cloud port (odd/tasks/xiaomi-home.md, T9).
//
// Ported from Xiaomi-cloud-tokens-extractor v1.5.1 (MIT); the notice lives in
// the module header and in idupi-server/docs/xiaomi-cloud.md. Everything here
// runs against a fake fetch: no network, no account, no real secrets.
//
// The crypto itself is pinned twice: the research's signed-nonce vector and an
// RC4 drop-1024 round trip. The higher flows (QR, region scan) then use the
// same primitives to build encrypted replies, so a broken signing or a broken
// RC4 fails the vector tests first instead of hiding behind a friendly fake.
//
// Run (from repo root):
//   node --test idupi-server/test/xiaomi-cloud.test.mjs

import test from "node:test";
import assert from "node:assert/strict";

import {
    XIAOMI_REGIONS,
    buildNonce,
    createXiaomiCloud,
    decryptParam,
    encryptParam,
    rc4,
    signNonce,
} from "../lib/xiaomi-cloud.mjs";

const SSECURITY = "MDEyMzQ1Njc4OWFiY2RlZg==";
const NONCE = "qrvM3e7/ABEiMw==";
const SIGNED_NONCE = "iiqTfOb4R/ivcMiLTQKC4WpEE/llDMfRKFvuf9SXYlc=";

function accountJson(value) {
    return "&&&START&&&" + JSON.stringify(value);
}

/** Router over fake fetch: handler returns a Response, or null for a 404. */
function fakeFetch(handler) {
    const calls = [];
    const fn = async (url, init = {}) => {
        const parsed = new URL(url);
        calls.push({ url: String(url), pathname: parsed.pathname, method: (init.method || "GET").toUpperCase() });
        const response = handler(parsed, init);
        return response || new Response("not found", { status: 404 });
    };
    fn.calls = calls;
    return fn;
}

/** The signed RC4 reply the client expects: base64 of the RC4 ciphertext. */
function signedReply(url, result) {
    const ssecurity = url.searchParams.get("ssecurity");
    const nonce = url.searchParams.get("_nonce");
    const key = signNonce(ssecurity, nonce);
    return new Response(encryptParam(key, JSON.stringify({ code: 0, result })), {
        status: 200,
        headers: { "content-type": "text/plain" },
    });
}

/** Decrypts the request's `data` parameter to prove the request round-trips. */
function requestData(url) {
    const key = signNonce(url.searchParams.get("ssecurity"), url.searchParams.get("_nonce"));
    const encrypted = url.searchParams.get("data");
    return encrypted ? JSON.parse(decryptParam(key, encrypted)) : null;
}

function regionOf(url) {
    const first = url.hostname.split(".")[0];
    return first === "api" ? "cn" : first;
}

// --- crypto ---------------------------------------------------------------

test("signed_nonce matches the research vector", () => {
    assert.equal(signNonce(SSECURITY, NONCE), SIGNED_NONCE);
});

test("nonce is 8 random bytes plus the big-endian minute stamp", () => {
    const millis = 1_700_000_000_000;
    const random = Buffer.from([1, 2, 3, 4, 5, 6, 7, 8]);
    const decoded = Buffer.from(buildNonce(millis, random), "base64");
    assert.equal(decoded.length, 12);
    assert.deepEqual(decoded.subarray(0, 8), random);
    assert.equal(decoded.readUInt32BE(8), Math.floor(millis / 60_000));
});

test("RC4 with the 1024-byte drop round-trips and depends on the drop", () => {
    const key = Buffer.from("0123456789abcdef", "utf8");
    const plain = Buffer.from("hola mundo, xiaomi", "utf8");
    const secret = rc4(key, plain);
    assert.deepEqual(rc4(key, secret), plain);
    assert.notDeepEqual(rc4(key, plain, 0), secret);
});

test("param encryption matches the signed nonce key", () => {
    const value = '{"did":"blt.1","pdid":1}';
    const encrypted = encryptParam(SIGNED_NONCE, value);
    assert.equal(decryptParam(SIGNED_NONCE, encrypted), value);
});

// --- QR login -------------------------------------------------------------

test("QR login returns the challenge and follows the location for serviceToken", async () => {
    const fetch = fakeFetch((url) => {
        if (url.pathname === "/longPolling/loginUrl") {
            return new Response(
                accountJson({
                    qr: "https://account.xiaomi.com/qr.png",
                    loginUrl: "https://account.xiaomi.com/longPolling/...?sid=xiaomiio",
                    lp: "https://account.xiaomi.com/lp?state=1",
                    timeout: 120000,
                }),
                { status: 200 },
            );
        }
        if (url.pathname === "/lp") {
            return new Response(
                accountJson({
                    userId: 123456,
                    ssecurity: SSECURITY,
                    location: "https://sts.api.io.mi.com/sts?step=1",
                }),
                { status: 200 },
            );
        }
        if (url.pathname === "/sts" && url.searchParams.get("step") === "1") {
            return new Response(null, {
                status: 302,
                headers: {
                    location: "/sts?step=2",
                    "set-cookie": "serviceToken=SERVICE-TOKEN; Path=/; Secure",
                },
            });
        }
        if (url.pathname === "/sts" && url.searchParams.get("step") === "2") {
            return new Response("<html>ok</html>", { status: 200 });
        }
        return null;
    });
    const cloud = createXiaomiCloud({ fetch });

    const challenge = await cloud.startQrLogin();
    assert.equal(challenge.loginUrl.includes("sid=xiaomiio"), true);

    const session = await cloud.awaitQrLogin(challenge);
    assert.deepEqual(session, {
        userId: "123456",
        ssecurity: SSECURITY,
        serviceToken: "SERVICE-TOKEN",
    });
});

test("QR login times out when the owner never scans", async () => {
    const fetch = fakeFetch((url) => {
        if (url.pathname === "/longPolling/loginUrl") {
            return new Response(accountJson({ qr: "https://q", loginUrl: "https://l", lp: "https://lp", timeout: 120000 }), { status: 200 });
        }
        if (url.pathname === "/lp") return new Response(accountJson({}), { status: 200 });
        return null;
    });
    const cloud = createXiaomiCloud({ fetch, pollIntervalMs: 5 });

    await assert.rejects(
        () => cloud.awaitQrLogin({ lp: "https://account.xiaomi.com/lp", timeout: 40 }),
        (err) => err && err.code === "TIMEOUT",
    );
});

// --- region scan ----------------------------------------------------------

test("region scan finds own and shared homes, beaconkeys, and survives a dead region", async () => {
    const token = "aabbccddeeff00112233445566778899";
    const fetch = fakeFetch((url) => {
        const region = regionOf(url);
        if (region === "de") return new Response("boom", { status: 500 });

        const empty = { homelist: [] };
        switch (url.pathname) {
            case "/app/v2/homeroom/gethome":
                return signedReply(url, region === "cn"
                    ? { homelist: [{ id: 1, name: "Casa" }] }
                    : empty);
            case "/app/v2/user/get_device_cnt":
                return signedReply(url, region === "cn"
                    ? { share: { share_family: [{ home_id: 2, home_owner: 99, home_name: "Mamá" }] } }
                    : { share: { share_family: [] } });
            case "/app/v2/home/home_device_list": {
                const data = requestData(url);
                const devices = data.home_id === 2
                    ? [
                        { did: "blt.123", name: "Pesa", model: "xiaomi.scales.ms113", mac: "AA:BB:CC:DD:EE:FF" },
                        { did: "blt.456", name: "Sensor", model: "lumi.sensor_ht" },
                    ]
                    : [{ did: "123456", name: "Purificador", model: "zhimi.airp.mb5", mac: "11:22:33:44:55:66", localip: "192.168.1.20", token }];
                return signedReply(url, { device_info: devices });
            }
            case "/app/v2/device/blt_get_beaconkey": {
                const data = requestData(url);
                if (data.did === "blt.123") return signedReply(url, { beaconkey: "BEACON-SECRET" });
                return signedReply(url, {});
            }
            default:
                return null;
        }
    });
    const logs = [];
    const cloud = createXiaomiCloud({
        fetch,
        log: { info: (line) => logs.push(line), warn: (line) => logs.push(line) },
    });
    const progress = [];

    const result = await cloud.fetchAllDevices(
        { userId: "1", ssecurity: SSECURITY, serviceToken: "SERVICE-TOKEN" },
        { onProgress: (entry) => progress.push(entry) },
    );

    assert.equal(result.failedRegions, 1, "only de fails");
    assert.equal(result.devices.length, 3);
    const wifi = result.devices.find((device) => device.did === "123456");
    assert.equal(wifi.token, token);
    assert.equal(wifi.ip, "192.168.1.20");
    assert.equal(wifi.home, "Casa");
    assert.equal(wifi.region, "cn");
    assert.equal(wifi.beaconkey, null);

    const withKey = result.devices.find((device) => device.did === "blt.123");
    assert.equal(withKey.beaconkey, "BEACON-SECRET");
    assert.equal(withKey.home, "Mamá");
    assert.equal(withKey.region, "cn");

    const withoutKey = result.devices.find((device) => device.did === "blt.456");
    assert.equal(withoutKey.beaconkey, null);

    assert.equal(progress.length, XIAOMI_REGIONS.length);
    assert.deepEqual(progress[progress.length - 1], {
        region: XIAOMI_REGIONS[XIAOMI_REGIONS.length - 1],
        index: XIAOMI_REGIONS.length - 1,
        total: XIAOMI_REGIONS.length,
        devicesFound: 3,
    });

    const joined = logs.join("\n");
    assert.match(joined, /region=cn devices=3/);
    for (const secret of [token, "BEACON-SECRET", "SERVICE-TOKEN", SSECURITY, "AA:BB:CC:DD:EE:FF"]) {
        assert.equal(joined.includes(secret), false, `log leaked ${secret}`);
    }
});

test("a region report never carries raw credentials", async () => {
    const fetch = fakeFetch((url) => {
        if (regionOf(url) !== "cn") return new Response("nope", { status: 403 });
        switch (url.pathname) {
            case "/app/v2/homeroom/gethome":
                return new Response("bad", { status: 500 });
            default:
                return new Response("bad", { status: 500 });
        }
    });
    const cloud = createXiaomiCloud({ fetch });
    await assert.rejects(
        () => cloud.fetchAllDevices({ userId: "1", ssecurity: SSECURITY, serviceToken: "SERVICE-TOKEN" }),
        (err) => err && /Xiaomi/.test(err.message) && !err.message.includes("SERVICE-TOKEN"),
    );
});
