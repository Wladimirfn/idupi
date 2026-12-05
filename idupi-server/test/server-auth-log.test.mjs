// Tests for the shared auth guard's rejection log (desk-hardening M4).
//
// The log must say WHY auth failed (kind and lengths) without ever printing a
// character of the presented token, of the expected token or of the
// Authorization header, and without echo of the request query.

import test from "node:test";
import assert from "node:assert/strict";

import { createAuthGuard } from "../../server-auth.mjs";

const EXPECTED = "deadbeefdeadbeefdeadbeefdeadbeef";

function fakeRes() {
    return {
        statusCode: null,
        body: null,
        headers: {},
        setHeader(name, value) {
            this.headers[String(name).toLowerCase()] = value;
        },
        writeHead(status) {
            this.statusCode = status;
            return this;
        },
        end(body) {
            this.body = body ?? "";
        },
    };
}

function fakeReq({ method = "GET", url = "/api/v1/status", authorization } = {}) {
    const headers = {};
    if (authorization !== undefined) headers.authorization = authorization;
    return {
        method,
        url,
        headers,
        socket: { remoteAddress: "127.0.0.1" },
    };
}

/** Runs the guard and returns the captured console.warn lines. */
function warnAndGuard(req) {
    const lines = [];
    const original = console.warn;
    console.warn = (...args) => lines.push(args.map(String).join(" "));
    try {
        const res = fakeRes();
        assert.equal(createAuthGuard(EXPECTED)(req, res), false);
        assert.equal(res.statusCode, 401);
        return { lines, res };
    } finally {
        console.warn = original;
    }
}

test("a missing header is logged by kind, pathname and address only", () => {
    const { lines } = warnAndGuard(fakeReq({ url: "/api/v1/status?token=SECRET123" }));
    assert.equal(lines.length, 1);
    const line = lines[0];
    assert.match(line, /missing_header/);
    assert.match(line, /GET \/api\/v1\/status /);
    assert.match(line, /127\.0\.0\.1/);
    assert.equal(line.includes("SECRET123"), false);
    assert.equal(line.includes("token="), false);
    assert.equal(line.includes("?"), false);
});

test("a malformed header logs its length, never its characters", () => {
    const header = "Basic abcdefghijklmnopqrstuvwxyz";
    const { lines } = warnAndGuard(fakeReq({ authorization: header }));
    const line = lines[0];
    assert.match(line, /malformed_header/);
    assert.match(line, new RegExp(`header_chars=${header.length}`));
    assert.equal(line.includes("Basic"), false);
    assert.equal(line.includes("abcdefghij"), false);
});

test("a token mismatch logs lengths only, no characters of either token", () => {
    const presented = "cafebabecafebabecafebabecafebabe";
    const { lines } = warnAndGuard(fakeReq({
        url: "/api/v1/desk/turns?access=SECRETQUERY#frag",
        authorization: `Bearer ${presented}`,
    }));
    const line = lines[0];
    assert.match(line, /token_mismatch/);
    assert.match(line, new RegExp(`presented_chars=${presented.length}`));
    assert.match(line, new RegExp(`expected_chars=${EXPECTED.length}`));
    assert.equal(line.includes(presented.slice(0, 6)), false);
    assert.equal(line.includes(EXPECTED.slice(0, 6)), false);
    assert.equal(line.includes("Bearer"), false);
    assert.equal(line.includes("SECRETQUERY"), false);
    assert.equal(line.includes("#"), false);
    // The path survives; only the query/fragment are dropped.
    assert.match(line, /\/api\/v1\/desk\/turns/);
});

test("invisible intruders are reported by position and code point only", () => {
    const presented = "deadbeef\u200Bdeadbeef";
    const { lines } = warnAndGuard(fakeReq({ authorization: `Bearer ${presented}` }));
    const line = lines[0];
    assert.match(line, /U\+200B/);
    assert.match(line, /pos 8/);
    // describeIntruders never prints the token's own characters.
    assert.equal(line.includes("deadbeef"), false);
});
