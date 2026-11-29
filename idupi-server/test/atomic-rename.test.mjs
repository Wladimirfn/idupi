import { test } from "node:test";
import assert from "node:assert/strict";
import { renameWithRetry } from "../lib/atomic-rename.mjs";

function failing(codes) {
    const calls = [];
    return {
        calls,
        rename(from, to) {
            calls.push([from, to]);
            const code = codes.shift();
            if (code) {
                const err = new Error(code);
                err.code = code;
                throw err;
            }
        },
    };
}

test("a transient EPERM is retried until the rename succeeds", () => {
    const fake = failing(["EPERM", "EBUSY"]);
    const slept = [];
    renameWithRetry("a.tmp", "a.json", { rename: fake.rename, sleep: (ms) => slept.push(ms) });
    assert.equal(fake.calls.length, 3);
    assert.deepEqual(slept, [15, 30]);
});

test("a non-transient error is thrown at once", () => {
    const fake = failing(["ENOENT"]);
    assert.throws(
        () => renameWithRetry("a.tmp", "a.json", { rename: fake.rename, sleep: () => {} }),
        { code: "ENOENT" },
    );
    assert.equal(fake.calls.length, 1);
});

test("a lock that never clears gives up after the last retry", () => {
    const fake = failing(Array(10).fill("EPERM"));
    assert.throws(
        () => renameWithRetry("a.tmp", "a.json", { rename: fake.rename, sleep: () => {} }),
        { code: "EPERM" },
    );
    assert.equal(fake.calls.length, 6);
});
