// Tests for the idupi-phone CLI helpers (phone-agent, T1): argument parsing
// and formatting only, no server and no network.
//
// Run (from repo root):
//   node --test idupi-server/test/idupi-phone-cli.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

import {
    actionFor,
    deskForwardRefusal,
    failureMessage,
    formatApprovals,
    formatApprovalWait,
    formatBytes,
    formatCalendarAgenda,
    formatCalendarFree,
    formatCalendarProposals,
    formatCommandList,
    formatCommandResult,
    formatDeskForwardResult,
    formatDeviceList,
    formatDuration,
    formatHealthAdb,
    formatHealthDigest,
    formatHealthMetrics,
    formatHealthRefresh,
    formatHealthSources,
    formatHealthSummary,
    formatMediaList,
    formatMediaPull,
    formatPhoneStatus,
    formatProposalCreated,
    formatXiaomiLink,
    parseArgs,
    turnGrantHeader,
    waitForDeskTurn,
    xiaomiLinkInstructions,
} from "../bin/idupi-phone.mjs";

test("parseArgs handles status, screen and their --json flag", () => {
    assert.deepEqual(parseArgs(["status"]), { command: "status", json: false });
    assert.deepEqual(parseArgs(["status", "--json"]), { command: "status", json: true });
    assert.deepEqual(parseArgs(["screen"]), { command: "screen", json: false });
    assert.deepEqual(parseArgs(["screen", "--json"]), { command: "screen", json: true });
    assert.equal(parseArgs(["status", "--nope"]).command, "help");
    assert.ok(parseArgs(["status", "extra"]).error);
});

test("parseArgs accepts the three tap target forms", () => {
    assert.deepEqual(parseArgs(["tap", "Iniciar", "sesión"]), {
        command: "tap",
        target: { text: "Iniciar sesión" },
    });
    assert.deepEqual(parseArgs(["tap", "--id", "com.app:id/ok"]), {
        command: "tap",
        target: { id: "com.app:id/ok" },
    });
    assert.deepEqual(parseArgs(["tap", "--xy", "10", "20"]), {
        command: "tap",
        target: { x: 10, y: 20 },
    });
    assert.deepEqual(parseArgs(["long-press", "Mensaje"]), {
        command: "long_press",
        target: { text: "Mensaje" },
    });
});

test("parseArgs rejects ambiguous or incomplete targets", () => {
    for (const argv of [
        ["tap"],
        ["tap", "texto", "--id", "x"],
        ["tap", "--xy", "10"],
        ["tap", "--xy", "a", "b"],
        ["tap", "--xy", "-1", "2"],
        ["long-press"],
        ["tap", "--unknown"],
    ]) {
        const parsed = parseArgs(argv);
        assert.equal(parsed.command, "help", argv.join(" "));
        assert.ok(parsed.error, argv.join(" "));
    }
});

test("the CLI forwards an owner turn grant header only when the env carries one", () => {
    assert.deepEqual(turnGrantHeader({}), {});
    assert.deepEqual(turnGrantHeader({ IDUPI_PHONE_TURN_GRANT: "" }), {});
    assert.deepEqual(turnGrantHeader({ IDUPI_PHONE_TURN_GRANT: 42 }), {});
    assert.deepEqual(turnGrantHeader(null), {});
    assert.deepEqual(
        turnGrantHeader({ IDUPI_PHONE_TURN_GRANT: "abc123" }),
        { "x-idupi-turn-grant": "abc123" },
    );
});

test("parseArgs handles type, scroll, global shortcuts, open and wait", () => {
    assert.deepEqual(parseArgs(["type", "hola", "mundo"]), {
        command: "type",
        text: "hola mundo",
        submit: false,
    });
    assert.deepEqual(parseArgs(["type", "hola", "--submit"]), {
        command: "type",
        text: "hola",
        submit: true,
    });
    assert.equal(parseArgs(["type"]).command, "help");
    assert.equal(parseArgs(["type", "--submit"]).command, "help");

    assert.deepEqual(parseArgs(["scroll", "up"]), { command: "scroll", direction: "up" });
    assert.equal(parseArgs(["scroll"]).command, "help");
    assert.equal(parseArgs(["scroll", "sideways"]).command, "help");

    for (const action of ["back", "home", "recents", "notifications"]) {
        assert.deepEqual(parseArgs([action]), { command: "global", action });
    }
    assert.deepEqual(parseArgs(["quick-settings"]), {
        command: "global",
        action: "quick_settings",
    });
    assert.equal(parseArgs(["back", "extra"]).command, "help");

    assert.deepEqual(parseArgs(["open", "Google", "Maps"]), {
        command: "open",
        app: "Google Maps",
    });
    assert.equal(parseArgs(["open"]).command, "help");

    assert.deepEqual(parseArgs(["wait", "250"]), { command: "wait", ms: 250 });
    assert.equal(parseArgs(["wait", "10001"]).command, "help");
    assert.equal(parseArgs(["wait", "-1"]).command, "help");
    assert.equal(parseArgs(["wait"]).command, "help");
});

test("parseArgs accepts only the desk ask forwarder", () => {
    assert.deepEqual(parseArgs(["desk", "ask", "abre", "Brave", "en", "mi", "computador"]), {
        command: "desk",
        action: "ask",
        text: "abre Brave en mi computador",
    });
    assert.deepEqual(parseArgs(["desk", "ask", "  hola  "]), {
        command: "desk",
        action: "ask",
        text: "hola",
    });
    assert.equal(parseArgs(["desk"]).command, "help");
    assert.equal(parseArgs(["desk", "abrir"]).command, "help");
    assert.equal(parseArgs(["desk", "ask"]).command, "help");
    assert.equal(parseArgs(["desk", "ask", "   "]).command, "help");
    assert.equal(parseArgs(["desk", "ask", "x".repeat(2001)]).command, "help");
    // The forwarder never enters the phone command queue.
    assert.equal(actionFor(parseArgs(["desk", "ask", "hola"])), null);
});

test("desk ask refuses to run inside a desk turn", () => {
    assert.equal(deskForwardRefusal({}), null);
    assert.equal(deskForwardRefusal({ IDUPI_DESK_TURN_ID: "" }), null);
    assert.match(
        deskForwardRefusal({ IDUPI_DESK_TURN_ID: "dst-0123456789ab" }),
        /pedido del escritorio/,
    );
});

test("parseArgs handles the settings screens (T7)", () => {
    for (const screen of ["device-care", "storage", "battery", "apps"]) {
        assert.deepEqual(parseArgs(["settings", screen]), { command: "settings", screen });
    }
    assert.deepEqual(parseArgs(["settings", "app", "com.whatsapp"]), {
        command: "settings",
        screen: "app",
        package: "com.whatsapp",
    });
    assert.deepEqual(actionFor(parseArgs(["settings", "device-care"])), {
        type: "settings",
        args: { screen: "device-care" },
    });
    assert.deepEqual(actionFor(parseArgs(["settings", "app", "com.whatsapp.w4b"])), {
        type: "settings",
        args: { screen: "app", package: "com.whatsapp.w4b" },
    });

    // The allowlist is closed: no screen outside it, no free-form extra words.
    assert.equal(parseArgs(["settings"]).command, "help");
    assert.equal(parseArgs(["settings", "wifi"]).command, "help");
    assert.equal(parseArgs(["settings", "device-care", "extra"]).command, "help");
    assert.equal(parseArgs(["settings", "app"]).command, "help");
    assert.equal(parseArgs(["settings", "app", "com.whatsapp", "extra"]).command, "help");
    assert.equal(parseArgs(["settings", "app", "whatsapp"]).command, "help");
    assert.equal(parseArgs(["settings", "app", "com..whatsapp"]).command, "help");
});

test("parseArgs handles the typed shell surface (T4)", () => {
    for (const topic of ["storage", "memory", "battery", "packages"]) {
        assert.deepEqual(parseArgs(["shell", "info", topic]), {
            command: "shell",
            action: "info",
            topic,
        });
    }
    assert.deepEqual(parseArgs(["shell", "trim-caches"]), {
        command: "shell",
        action: "trim-caches",
    });
    assert.deepEqual(parseArgs(["shell", "force-stop", "com.whatsapp"]), {
        command: "shell",
        action: "force-stop",
        package: "com.whatsapp",
    });
    assert.deepEqual(parseArgs(["shell", "background", "com.whatsapp", "ignore"]), {
        command: "shell",
        action: "background",
        package: "com.whatsapp",
        mode: "ignore",
    });
    assert.deepEqual(parseArgs(["shell", "background", "com.whatsapp", "allow"]), {
        command: "shell",
        action: "background",
        package: "com.whatsapp",
        mode: "allow",
    });
    assert.deepEqual(parseArgs(["shell", "disable", "com.facebook.katana"]), {
        command: "shell",
        action: "disable",
        package: "com.facebook.katana",
    });
    assert.deepEqual(parseArgs(["shell", "enable", "com.facebook.katana"]), {
        command: "shell",
        action: "enable",
        package: "com.facebook.katana",
    });

    // The wire shape the agent sends for each parsed action.
    assert.deepEqual(actionFor(parseArgs(["shell", "info", "memory"])), {
        type: "shell",
        args: { action: "info", topic: "memory" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "trim-caches"])), {
        type: "shell",
        args: { action: "trim-caches" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "force-stop", "com.whatsapp"])), {
        type: "shell",
        args: { action: "force-stop", package: "com.whatsapp" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "background", "com.whatsapp", "ignore"])), {
        type: "shell",
        args: { action: "background", package: "com.whatsapp", mode: "ignore" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "disable", "com.facebook.katana"])), {
        type: "shell",
        args: { action: "disable", package: "com.facebook.katana" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "enable", "com.facebook.katana"])), {
        type: "shell",
        args: { action: "enable", package: "com.facebook.katana" },
    });

    // Closed surface: no action outside the contract, no missing or extra arg.
    for (const argv of [
        ["shell"],
        ["shell", "exec"],
        ["shell", "exec", "rm -rf /"],
        ["shell", "info"],
        ["shell", "info", "wifi"],
        ["shell", "info", "storage", "extra"],
        ["shell", "trim-caches", "now"],
        ["shell", "force-stop"],
        ["shell", "force-stop", "whatsapp"],
        ["shell", "force-stop", "com..whatsapp"],
        ["shell", "force-stop", "com.whatsapp", "extra"],
        ["shell", "background"],
        ["shell", "background", "com.whatsapp"],
        ["shell", "background", "com.whatsapp", "stop"],
        ["shell", "disable"],
        ["shell", "enable", "com.whatsapp", "extra"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
    }

    // The protected packages are refused here too, except for the undo. The
    // bare `android` id never passes the package regex, so only dotted ids are
    // reachable.
    for (const packageName of ["com.idupi.app", "com.android.systemui"]) {
        assert.equal(parseArgs(["shell", "force-stop", packageName]).command, "help");
        assert.equal(parseArgs(["shell", "disable", packageName]).command, "help");
        assert.equal(
            parseArgs(["shell", "background", packageName, "ignore"]).command,
            "help",
        );
        assert.equal(parseArgs(["shell", "enable", packageName]).command, "shell");
    }
    assert.equal(parseArgs(["shell", "force-stop", "android"]).command, "help");
});

test("parseArgs handles shell scan, uninstall and the batch plan (T4b)", () => {
    assert.deepEqual(parseArgs(["shell", "scan"]), {
        command: "shell",
        action: "scan",
    });
    assert.deepEqual(parseArgs(["shell", "uninstall", "com.facebook.katana"]), {
        command: "shell",
        action: "uninstall",
        package: "com.facebook.katana",
    });

    const steps = [
        { action: "trim-caches" },
        { action: "disable", package: "com.facebook.katana" },
    ];
    assert.deepEqual(parseArgs(["shell", "batch", JSON.stringify(steps)]), {
        command: "shell",
        action: "batch",
        steps,
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "batch", JSON.stringify(steps)])), {
        type: "shell",
        args: { action: "batch", steps },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "scan"])), {
        type: "shell",
        args: { action: "scan" },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "uninstall", "com.facebook.katana"])), {
        type: "shell",
        args: { action: "uninstall", package: "com.facebook.katana" },
    });

    // The protected list also covers uninstall, and the batch is one argument.
    for (const argv of [
        ["shell", "scan", "extra"],
        ["shell", "uninstall"],
        ["shell", "uninstall", "com.idupi.app"],
        ["shell", "uninstall", "com.android.systemui"],
        ["shell", "uninstall", "whatsapp"],
        ["shell", "batch"],
        ["shell", "batch", "not json"],
        ["shell", "batch", "{}"],
        ["shell", "batch", JSON.stringify(steps), "extra"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("shell batch reads the JSON plan from a file with @path", async (t) => {
    const dir = await mkdtemp(join(tmpdir(), "idupi-phone-batch-"));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const file = join(dir, "plan.json");
    const steps = [
        { action: "trim-caches" },
        { action: "uninstall", package: "com.facebook.katana" },
    ];
    await writeFile(file, JSON.stringify(steps), "utf8");

    assert.deepEqual(parseArgs(["shell", "batch", `@${file}`]), {
        command: "shell",
        action: "batch",
        steps,
    });
});

test("parseArgs handles shell info processes, free-ram and standby (phone-guardian T3)", () => {
    assert.deepEqual(parseArgs(["shell", "info", "processes"]), {
        command: "shell",
        action: "info",
        topic: "processes",
    });
    assert.deepEqual(parseArgs(["shell", "free-ram"]), {
        command: "shell",
        action: "free-ram",
    });
    assert.deepEqual(
        parseArgs(["shell", "free-ram", "com.facebook.katana", "com.instagram.android"]),
        {
            command: "shell",
            action: "free-ram",
            packages: ["com.facebook.katana", "com.instagram.android"],
        },
    );
    assert.deepEqual(actionFor(parseArgs(["shell", "free-ram", "com.facebook.katana"])), {
        type: "shell",
        args: { action: "free-ram", packages: ["com.facebook.katana"] },
    });
    assert.deepEqual(actionFor(parseArgs(["shell", "free-ram"])), {
        type: "shell",
        args: { action: "free-ram" },
    });

    for (const bucket of ["active", "working_set", "frequent", "rare", "restricted"]) {
        assert.deepEqual(parseArgs(["shell", "standby", "com.facebook.katana", bucket]), {
            command: "shell",
            action: "standby",
            package: "com.facebook.katana",
            bucket,
        });
    }
    assert.deepEqual(
        actionFor(parseArgs(["shell", "standby", "com.facebook.katana", "restricted"])),
        {
            type: "shell",
            args: { action: "standby", package: "com.facebook.katana", bucket: "restricted" },
        },
    );

    for (const argv of [
        ["shell", "free-ram", "whatsapp"],
        ["shell", "free-ram", "com.idupi.app"],
        ["shell", "free-ram", "com.android.systemui"],
        ["shell", "free-ram", ...Array.from({ length: 21 }, (_, index) => `com.app${index}`)],
        ["shell", "standby"],
        ["shell", "standby", "com.x.y"],
        ["shell", "standby", "com.x.y", "cached"],
        ["shell", "standby", "com.idupi.app", "rare"],
        ["shell", "standby", "com.x.y", "rare", "extra"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("parseArgs handles the guardian surface (phone-guardian T3)", () => {
    assert.deepEqual(parseArgs(["guardian", "list"]), { command: "guardian", action: "list" });
    assert.deepEqual(parseArgs(["guardian", "run"]), { command: "guardian", action: "run" });
    assert.deepEqual(parseArgs(["guardian", "add", "com.facebook.katana", "strict"]), {
        command: "guardian",
        action: "add",
        package: "com.facebook.katana",
        level: "strict",
    });
    assert.deepEqual(parseArgs(["guardian", "remove", "com.facebook.katana"]), {
        command: "guardian",
        action: "remove",
        package: "com.facebook.katana",
    });
    assert.deepEqual(actionFor(parseArgs(["guardian", "add", "com.facebook.katana", "stop"])), {
        type: "guardian",
        args: { action: "add", package: "com.facebook.katana", level: "stop" },
    });
    assert.deepEqual(actionFor(parseArgs(["guardian", "list"])), {
        type: "guardian",
        args: { action: "list" },
    });
    for (const level of ["none", "background", "strict", "stop"]) {
        assert.equal(parseArgs(["guardian", "add", "com.x.y", level]).level, level);
    }

    for (const argv of [
        ["guardian"],
        ["guardian", "exec"],
        ["guardian", "list", "extra"],
        ["guardian", "run", "extra"],
        ["guardian", "add"],
        ["guardian", "add", "com.x.y"],
        ["guardian", "add", "whatsapp", "strict"],
        ["guardian", "add", "com.x.y", "high"],
        ["guardian", "add", "com.x.y", "strict", "extra"],
        ["guardian", "remove"],
        ["guardian", "remove", "whatsapp"],
        ["guardian", "remove", "com.x.y", "extra"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("parseArgs handles the devices surface (lan-devices T4)", () => {
    assert.deepEqual(parseArgs(["devices", "list"]), { command: "devices", action: "list" });
    assert.deepEqual(parseArgs(["devices", "scan"]), { command: "devices", action: "scan" });
    assert.deepEqual(parseArgs(["devices", "pair", "dev1"]), {
        command: "devices",
        action: "pair",
        id: "dev1",
    });
    // An id with spaces is one quoted argv element; the phone resolves names.
    assert.deepEqual(parseArgs(["devices", "pair", "LG webOS TV E533"]), {
        command: "devices",
        action: "pair",
        id: "LG webOS TV E533",
    });
    assert.deepEqual(parseArgs(["devices", "pin", "dev1", "1A2B3C"]), {
        command: "devices",
        action: "pin",
        id: "dev1",
        pin: "1A2B3C",
    });
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "power_off"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "power_off" },
    });
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "volume_set", "30"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "volume_set", value: "30" },
    });
    // Volume read and stepped relative volume (phone volume fix).
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "volume_get"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "volume_get" },
    });
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "volume_down", "4"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "volume_down", value: "4" },
    });
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "volume_up", "5"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "volume_up", value: "5" },
    });
    // Without a step count the action keeps the single-step form.
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "volume_up"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "volume_up" },
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "do", "dev1", "volume_get"])), {
        type: "devices",
        args: { action: "do", id: "dev1", do: { action: "volume_get" } },
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "do", "dev1", "volume_down", "4"])), {
        type: "devices",
        args: { action: "do", id: "dev1", do: { action: "volume_down", value: "4" } },
    });
    // The remaining words become a launch label, so an unquoted name works.
    assert.deepEqual(parseArgs(["devices", "do", "dev1", "launch", "YouTube", "TV"]), {
        command: "devices",
        action: "do",
        id: "dev1",
        do: { action: "launch", value: "YouTube TV" },
    });

    // Wire shape the agent sends.
    assert.deepEqual(actionFor(parseArgs(["devices", "list"])), {
        type: "devices",
        args: { action: "list" },
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "pair", "dev1"])), {
        type: "devices",
        args: { action: "pair", id: "dev1" },
    });
    assert.deepEqual(
        actionFor(parseArgs(["devices", "pin", "dev1", "A1B2C3"])),
        {
            type: "devices",
            args: { action: "pin", id: "dev1", pin: "A1B2C3" },
        },
    );
    assert.deepEqual(
        actionFor(parseArgs(["devices", "do", "dev1", "open_url", "https://example.com"])),
        {
            type: "devices",
            args: {
                action: "do",
                id: "dev1",
                do: { action: "open_url", value: "https://example.com" },
            },
        },
    );

    const validValues = {
        volume_set: "30",
        mute: "on",
        key: "home",
        launch: "Netflix",
        open_url: "https://www.netflix.com",
        input: "HDMI1",
    };
    for (const [doAction, value] of Object.entries(validValues)) {
        assert.equal(
            parseArgs(["devices", "do", "dev1", doAction, value]).do.action,
            doAction,
        );
    }
    for (const key of ["home", "back", "up", "down", "left", "right", "ok", "play", "pause", "menu"]) {
        assert.deepEqual(parseArgs(["devices", "do", "dev1", "key", key]).do, {
            action: "key",
            value: key,
        });
    }

    // home-control T3: `set` labels with a room and/or a nickname.
    assert.deepEqual(parseArgs(["devices", "set", "dev1", "--room", "Living"]), {
        command: "devices",
        action: "set",
        id: "dev1",
        room: "Living",
    });
    assert.deepEqual(parseArgs(["devices", "set", "dev1", "--nickname", "Tele grande"]), {
        command: "devices",
        action: "set",
        id: "dev1",
        nickname: "Tele grande",
    });
    assert.deepEqual(
        parseArgs(["devices", "set", "dev1", "--room", "Cuarto", "--nickname", "Tele chica"]),
        {
            command: "devices",
            action: "set",
            id: "dev1",
            room: "Cuarto",
            nickname: "Tele chica",
        },
    );
    assert.deepEqual(
        actionFor(parseArgs([
            "devices", "set", "dev1", "--room", "Living", "--nickname", "Tele grande",
        ])),
        {
            type: "devices",
            args: { action: "set", id: "dev1", room: "Living", nickname: "Tele grande" },
        },
    );

    // home-control T9: care, explain/apply/revert and the network-adb actions.
    for (const op of ["options", "info", "updates", "optimize"]) {
        assert.deepEqual(parseArgs(["devices", "care", "dev1", op]), {
            command: "devices",
            action: "care",
            id: "dev1",
            op,
        });
    }
    for (const action of ["explain", "apply", "revert"]) {
        assert.deepEqual(parseArgs(["devices", action, "dev1", "lg.homepromotion"]), {
            command: "devices",
            action,
            id: "dev1",
            key: "lg.homepromotion",
        });
    }
    assert.deepEqual(parseArgs(["devices", "adb-pair", "dev1", "37123", "123456"]), {
        command: "devices",
        action: "adb-pair",
        id: "dev1",
        port: 37123,
        code: "123456",
    });
    assert.deepEqual(
        parseArgs(["devices", "adb-pair", "dev1", "37123", "123456", "--host", "192.168.1.12"]),
        {
            command: "devices",
            action: "adb-pair",
            id: "dev1",
            port: 37123,
            code: "123456",
            host: "192.168.1.12",
        },
    );
    assert.deepEqual(parseArgs(["devices", "adb-connect", "dev1"]), {
        command: "devices",
        action: "adb-connect",
        id: "dev1",
    });
    assert.deepEqual(parseArgs(["devices", "adb-connect", "dev1", "65535"]), {
        command: "devices",
        action: "adb-connect",
        id: "dev1",
        port: 65535,
    });
    assert.deepEqual(
        parseArgs(["devices", "adb-shell", "dev1", "getprop", "ro.build.version.release"]),
        {
            command: "devices",
            action: "adb-shell",
            id: "dev1",
            cmd: "getprop ro.build.version.release",
        },
    );

    // Wire shape the agent sends for the T9 actions.
    assert.deepEqual(actionFor(parseArgs(["devices", "care", "dev1", "options"])), {
        type: "devices",
        args: { action: "care", id: "dev1", op: "options" },
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "apply", "dev1", "lg.homepromotion"])), {
        type: "devices",
        args: { action: "apply", id: "dev1", key: "lg.homepromotion" },
    });
    assert.deepEqual(
        actionFor(parseArgs([
            "devices", "adb-pair", "dev1", "37123", "123456", "--host", "192.168.1.12",
        ])),
        {
            type: "devices",
            args: {
                action: "adb-pair",
                id: "dev1",
                port: 37123,
                code: "123456",
                host: "192.168.1.12",
            },
        },
    );
    assert.deepEqual(actionFor(parseArgs(["devices", "adb-connect", "dev1", "5555"])), {
        type: "devices",
        args: { action: "adb-connect", id: "dev1", port: 5555 },
    });
    assert.deepEqual(
        actionFor(parseArgs(["devices", "adb-shell", "dev1", "pm", "list", "packages"])),
        {
            type: "devices",
            args: { action: "adb-shell", id: "dev1", cmd: "pm list packages" },
        },
    );

    for (const argv of [
        ["devices"],
        ["devices", "exec"],
        ["devices", "list", "extra"],
        ["devices", "scan", "extra"],
        ["devices", "pair"],
        ["devices", "pair", ""],
        ["devices", "pair", "x".repeat(121)],
        ["devices", "pair", "dev1", "extra"],
        ["devices", "pin", "dev1"],
        ["devices", "pin", "dev1", "123"],
        ["devices", "pin", "dev1", "123456789"],
        ["devices", "pin", "dev1", "zzzz"],
        ["devices", "pin", "dev1", "1234", "extra"],
        ["devices", "do"],
        ["devices", "do", "dev1"],
        ["devices", "do", "dev1", "exec"],
        ["devices", "do", "dev1", "power_off", "extra"],
        ["devices", "do", "dev1", "volume_set"],
        ["devices", "do", "dev1", "volume_set", "101"],
        // Volume steps are 1..50 and volume_get takes no value.
        ["devices", "do", "dev1", "volume_get", "1"],
        ["devices", "do", "dev1", "volume_down", "0"],
        ["devices", "do", "dev1", "volume_down", "51"],
        ["devices", "do", "dev1", "volume_up", "4.5"],
        ["devices", "do", "dev1", "volume_up", "abc"],
        ["devices", "do", "dev1", "mute", "maybe"],
        ["devices", "do", "dev1", "key", "power"],
        ["devices", "do", "dev1", "open_url", "file:///etc/passwd"],
        ["devices", "do", "dev1", "launch"],
        // home-control T3: set needs an id and at least one 1..40 char label.
        ["devices", "set"],
        ["devices", "set", "dev1"],
        ["devices", "set", "", "--room", "Living"],
        ["devices", "set", "dev1", "--room"],
        ["devices", "set", "dev1", "--room", ""],
        ["devices", "set", "dev1", "--room", "x".repeat(41)],
        ["devices", "set", "dev1", "--nickname", "x".repeat(41)],
        ["devices", "set", "dev1", "--room", "Living", "--room", "Cuarto"],
        ["devices", "set", "dev1", "--bogus", "Living"],
        ["devices", "set", "dev1", "Living"],
        ["devices", "set", "dev1", "--room", "--nickname", "x"],
        // home-control T9: care/explain/apply/revert/adb-* are closed shapes.
        ["devices", "care", "dev1"],
        ["devices", "care", "dev1", "exec"],
        ["devices", "care", "dev1", "options", "extra"],
        ["devices", "explain", "dev1"],
        ["devices", "explain", "dev1", "ab"],
        ["devices", "apply", "dev1", "UPPER"],
        ["devices", "revert", "dev1", "x".repeat(61)],
        ["devices", "adb-pair", "dev1", "37123"],
        ["devices", "adb-pair", "dev1", "0", "123456"],
        ["devices", "adb-pair", "dev1", "65536", "123456"],
        ["devices", "adb-pair", "dev1", "37123", "12345"],
        ["devices", "adb-pair", "dev1", "37123", "123456", "--host"],
        ["devices", "adb-pair", "dev1", "37123", "123456", "--bogus", "x"],
        ["devices", "adb-pair", "dev1", "37123", "123456", "--host", "a b"],
        ["devices", "adb-connect"],
        ["devices", "adb-connect", "dev1", "0"],
        ["devices", "adb-connect", "dev1", "65536"],
        ["devices", "adb-connect", "dev1", "5555", "extra"],
        ["devices", "adb-shell", "dev1"],
        ["devices", "adb-shell", "dev1", "   "],
        ["devices", "adb-shell", "dev1", "x".repeat(2001)],
        ["devices", "adb-shell", "dev1", "ls", "\0"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("parseArgs handles devices get and the Xiaomi do actions (T5)", () => {
    assert.deepEqual(parseArgs(["devices", "get", "xiaomi:1"]), {
        command: "devices",
        action: "get",
        id: "xiaomi:1",
    });
    assert.deepEqual(parseArgs(["devices", "get", "xiaomi:1", "humidity"]), {
        command: "devices",
        action: "get",
        id: "xiaomi:1",
        sensor: "humidity",
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "get", "xiaomi:1"])), {
        type: "devices",
        args: { action: "get", id: "xiaomi:1" },
    });
    assert.deepEqual(actionFor(parseArgs(["devices", "get", "xiaomi:1", "relative-humidity"])), {
        type: "devices",
        args: { action: "get", id: "xiaomi:1", sensor: "relative-humidity" },
    });

    const validDo = {
        power: ["on", "off"],
        mode: ["0", "1", "12"],
        fan_level: ["0", "3"],
        brightness: ["1", "100"],
        target_temperature: ["16", "24", "32"],
        action: ["toggle", "reset-filter-life", "set_mode"],
    };
    for (const [doAction, values] of Object.entries(validDo)) {
        for (const value of values) {
            assert.deepEqual(parseArgs(["devices", "do", "xiaomi:1", doAction, value]), {
                command: "devices",
                action: "do",
                id: "xiaomi:1",
                do: { action: doAction, value },
            });
        }
    }
    assert.deepEqual(
        actionFor(parseArgs(["devices", "do", "xiaomi:1", "mode", "1"])),
        {
            type: "devices",
            args: { action: "do", id: "xiaomi:1", do: { action: "mode", value: "1" } },
        },
    );

    for (const argv of [
        ["devices", "get"],
        ["devices", "get", ""],
        ["devices", "get", "xiaomi:1", "a"],
        ["devices", "get", "xiaomi:1", "relative humidity"],
        ["devices", "get", "xiaomi:1", "x".repeat(41)],
        ["devices", "get", "xiaomi:1", "humidity", "extra"],
        ["devices", "do", "xiaomi:1", "power"],
        ["devices", "do", "xiaomi:1", "power", "maybe"],
        ["devices", "do", "xiaomi:1", "mode"],
        ["devices", "do", "xiaomi:1", "mode", "abc"],
        ["devices", "do", "xiaomi:1", "mode", "1234"],
        ["devices", "do", "xiaomi:1", "fan_level", "1.5"],
        ["devices", "do", "xiaomi:1", "brightness", "0"],
        ["devices", "do", "xiaomi:1", "brightness", "101"],
        ["devices", "do", "xiaomi:1", "target_temperature", "15"],
        ["devices", "do", "xiaomi:1", "target_temperature", "33"],
        ["devices", "do", "xiaomi:1", "action", "a"],
        ["devices", "do", "xiaomi:1", "action", "UPPER"],
        ["devices", "do", "xiaomi:1", "action", "reset filter"],
    ]) {
        const parsed = parseArgs(argv);
        assert.equal(parsed.command, "help", JSON.stringify(argv));
        assert.ok(parsed.error, JSON.stringify(argv));
    }

    // The help/usage surface mentions the new Xiaomi actions.
    const usage = parseArgs(["devices"]).error;
    assert.match(usage, /devices get <id> \[sensor\]/);
    for (const doAction of [
        "power", "mode", "fan_level", "brightness", "target_temperature", "action",
    ]) {
        assert.ok(usage.includes(doAction), doAction);
    }
});

test("parseArgs handles the Xiaomi account link (T9)", () => {
    assert.deepEqual(parseArgs(["xiaomi", "link"]), { command: "xiaomi", action: "link" });
    assert.deepEqual(parseArgs(["xiaomi", "status"]), {
        command: "xiaomi",
        action: "status",
        json: false,
    });
    assert.deepEqual(parseArgs(["xiaomi", "status", "--json"]), {
        command: "xiaomi",
        action: "status",
        json: true,
    });
    for (const argv of [
        ["xiaomi"],
        ["xiaomi", "link", "extra"],
        ["xiaomi", "connect"],
        ["xiaomi", "status", "--nope"],
    ]) {
        const parsed = parseArgs(argv);
        assert.equal(parsed.command, "help", argv.join(" "));
        assert.ok(parsed.error, argv.join(" "));
    }

    // A subcommand is required; the usage hint names the command it belongs to.
    assert.match(parseArgs(["xiaomi"]).error, /xiaomi/i);
});

test("formatXiaomiLink prints states and the device count, never a secret", () => {
    const waiting = formatXiaomiLink({
        linkId: "xln-abc123def456",
        state: "waiting",
        regionsDone: 0,
        regionsTotal: 8,
        deviceCount: 0,
        expiresAt: "2026-11-29T12:10:00.000Z",
    });
    assert.match(waiting, /Esperando/);
    assert.match(waiting, /0\/8/);

    const scanning = formatXiaomiLink({
        linkId: "xln-abc123def456",
        state: "scanning",
        regionsDone: 3,
        regionsTotal: 8,
        deviceCount: 1,
    });
    assert.match(scanning, /3\/8/);

    const ready = formatXiaomiLink({
        linkId: "xln-abc123def456",
        state: "ready",
        regionsDone: 8,
        regionsTotal: 8,
        deviceCount: 4,
    });
    assert.match(ready, /4 dispositivos|4 devices/);

    const failed = formatXiaomiLink({
        linkId: "xln-abc123def456",
        state: "failed",
        regionsDone: 0,
        regionsTotal: 8,
        deviceCount: 0,
        error: "El código QR venció. Genera uno nuevo.",
    });
    assert.match(failed, /El código QR venció/);

    const expired = formatXiaomiLink({
        linkId: "xln-abc123def456",
        state: "expired",
        regionsDone: 8,
        regionsTotal: 8,
        deviceCount: 0,
    });
    assert.match(expired, /venci/i);

    // A device count is all the CLI ever prints about the payload.
    const readyText = JSON.stringify(ready);
    for (const secret of ["token", "beaconkey", "ssecurity", "serviceToken"]) {
        assert.equal(readyText.includes(secret), false, secret);
    }
});

test("xiaomi link starts a password link and sends the owner to the phone", () => {
    // The CLI POSTs no body, so the routes start the password method: there is
    // no QR loginUrl to print, and the owner must finish on the phone.
    const instructions = xiaomiLinkInstructions();
    assert.match(instructions, /teléfono/);
    assert.match(instructions, /usuario y clave/);
    assert.match(instructions, /Esta PC no recibe la clave/);
    assert.equal(instructions.includes("http"), false, "no URL is printed");

    // needs_credentials is a live state the poll must wait through, with its own
    // Spanish line instead of the raw state key or an undefined label.
    const waiting = formatXiaomiLink({
        linkId: "xln-abc123def456",
        method: "password",
        state: "needs_credentials",
        regionsDone: 0,
        regionsTotal: 8,
        deviceCount: 0,
    });
    assert.match(waiting, /teléfono/);
    assert.equal(waiting.includes("needs_credentials"), false);
    assert.equal(waiting.includes("undefined"), false);
});

test("formatDeviceList keeps the 10 columns and tolerates older 8-column phones (T5)", () => {
    const ten = [
        "xiaomi:1\tPurificador\txiaomi\t192.168.1.20\txiaomi-miio\t0\tLiving\tPurificador grande\t" +
            "zhimi.airp.mb5\tpower=on|off;mode=0:Automático,1:Dormir;sensors=temperature,filter-life-level",
        "lg-tv-1a2b3c\tTele grande\ttv\t192.168.1.30\tlg-webos\t1\tLiving\t-\tOLED55\tvolume,power",
    ].join("\n");
    assert.equal(formatDeviceList(ten), ten);

    // An older phone sends only the 8 columns: model and controls read as "-".
    const eight = "lg-tv-1a2b3c\tTele grande\ttv\t192.168.1.30\tlg-webos\t1\tLiving\t-";
    assert.equal(
        formatDeviceList(eight),
        eight + "\t-\t-",
    );

    // Blank lines are dropped; a row with fewer than 8 fields is left alone.
    assert.equal(
        formatDeviceList("\n" + eight + "\n\n"),
        eight + "\t-\t-",
    );
    assert.equal(formatDeviceList(""), "");
    assert.equal(formatDeviceList(null), "");
});

test("parseArgs handles reply and open-alert (alert-actions T1)", () => {
    assert.deepEqual(parseArgs(["reply", "whatsapp|Gustavo", "Sí", "se", "puede"]), {
        command: "reply",
        conversationKey: "whatsapp|Gustavo",
        text: "Sí se puede",
    });
    assert.deepEqual(
        actionFor(parseArgs(["reply", "whatsapp|Gustavo", "Sí", "se", "puede"])),
        {
            type: "reply",
            args: { conversationKey: "whatsapp|Gustavo", text: "Sí se puede" },
        },
    );

    assert.deepEqual(parseArgs(["open-alert", "whatsapp|Gustavo"]), {
        command: "open-alert",
        conversationKey: "whatsapp|Gustavo",
    });
    assert.deepEqual(parseArgs(["open-alert", "inb-1a2b3c4d5e6f"]), {
        command: "open-alert",
        alertId: "inb-1a2b3c4d5e6f",
    });
    assert.deepEqual(actionFor(parseArgs(["open-alert", "whatsapp|Gustavo"])), {
        type: "open-alert",
        args: { conversationKey: "whatsapp|Gustavo" },
    });
    assert.deepEqual(actionFor(parseArgs(["open-alert", "inb-1a2b3c4d5e6f"])), {
        type: "open-alert",
        args: { alertId: "inb-1a2b3c4d5e6f" },
    });

    for (const argv of [
        ["reply"],
        ["reply", "whatsapp|Gustavo"],
        ["reply", "", "hola"],
        ["reply", "whatsapp|Gustavo", "   "],
        ["open-alert"],
        ["open-alert", "whatsapp|Gustavo", "extra"],
        ["open-alert", "   "],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("parseArgs handles message and contacts (agent-direct-actions T4)", () => {
    assert.deepEqual(parseArgs(["message", "whatsapp", "mi cachonín amada", "hola", "mi", "amor"]), {
        command: "message",
        app: "whatsapp",
        to: "mi cachonín amada",
        text: "hola mi amor",
    });
    assert.deepEqual(actionFor(parseArgs(["message", "whatsapp", "mi cachonín amada", "hola"])), {
        type: "message",
        args: { app: "whatsapp", to: "mi cachonín amada", text: "hola" },
    });
    for (const app of ["whatsapp", "telegram", "messenger", "instagram", "sms"]) {
        assert.equal(parseArgs(["message", app, "Ana", "hola"]).app, app);
    }

    assert.deepEqual(parseArgs(["contacts", "amada"]), { command: "contacts", query: "amada" });
    assert.deepEqual(parseArgs(["contacts", "mi", "cachonín", "amada"]), {
        command: "contacts",
        query: "mi cachonín amada",
    });
    assert.deepEqual(actionFor(parseArgs(["contacts", "amada"])), {
        type: "contacts",
        args: { query: "amada" },
    });

    for (const argv of [
        ["message"],
        ["message", "whatsapp"],
        ["message", "whatsapp", "Ana"],
        ["message", "whatsapp", "", "hola"],
        ["message", "whatsapp", "Ana", "   "],
        ["message", "signal", "Ana", "hola"],
        ["contacts"],
        ["contacts", "   "],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("parseArgs covers log, help and unknown input", () => {
    assert.deepEqual(parseArgs(["log"]), { command: "log" });
    assert.equal(parseArgs(["log", "extra"]).command, "help");
    assert.deepEqual(parseArgs(["help"]), { command: "help" });
    assert.deepEqual(parseArgs(["--help"]), { command: "help" });
    assert.deepEqual(parseArgs(["-h"]), { command: "help" });

    const noArgs = parseArgs([]);
    assert.equal(noArgs.command, "help");
    assert.match(noArgs.error, /Falta el comando/);

    const unknown = parseArgs(["teleport"]);
    assert.equal(unknown.command, "help");
    assert.match(unknown.error, /Comando desconocido/);

    const flag = parseArgs(["--wat"]);
    assert.equal(flag.command, "help");
    assert.match(flag.error, /Opción desconocida/);
});

test("formatBytes renders binary units and degrades to ?", () => {
    assert.equal(formatBytes(0), "0 B");
    assert.equal(formatBytes(1024), "1.0 KB");
    assert.equal(formatBytes(8 * 1024 ** 3), "8.0 GB");
    assert.equal(formatBytes(undefined), "?");
    assert.equal(formatBytes(-5), "?");
});

test("formatDuration renders minutes and hours", () => {
    assert.equal(formatDuration(0), "0 min");
    assert.equal(formatDuration(42), "42 min");
    assert.equal(formatDuration(60), "1 h");
    assert.equal(formatDuration(65), "1 h 5 min");
    assert.equal(formatDuration("nope"), "?");
});

test("formatPhoneStatus prints the full summary", () => {
    const payload = {
        online: true,
        lastSeenAt: "2026-11-24T11:59:48.000Z",
        latest: {
            receivedAt: "2026-11-24T11:59:48.000Z",
            battery: { percent: 87, charging: true, temperatureC: 31.24 },
            signal: { level: 4, dbm: -78, operator: "Claro", networkType: "LTE" },
            network: { kind: "wifi", ssid: "Casa", rssiDbm: -55 },
            memory: { usedBytes: 4 * 1024 ** 3, totalBytes: 8 * 1024 ** 3 },
            storage: { usedBytes: 48 * 1024 ** 3, totalBytes: 128 * 1024 ** 3 },
            foregroundApp: { label: "WhatsApp", packageName: "com.whatsapp" },
            topAppsToday: [
                { label: "WhatsApp", minutes: 42 },
                { label: "Chrome", minutes: 65 },
            ],
            largestApps: [
                {
                    label: "WhatsApp",
                    packageName: "com.whatsapp",
                    totalBytes: 2 * 1024 ** 3,
                    cacheBytes: 1024 ** 3,
                },
                {
                    label: "Chrome",
                    packageName: "com.android.chrome",
                    totalBytes: 512 * 1024 ** 2,
                    cacheBytes: 0,
                },
            ],
        },
    };

    const text = formatPhoneStatus(payload, Date.parse("2026-11-24T12:00:00.000Z"));
    assert.match(text, /^Teléfono: en línea \(visto hace 12 s\)$/m);
    assert.match(text, /^Batería: 87% \(cargando\) 31\.2 °C$/m);
    assert.match(text, /^Señal: 4\/5 · -78 dBm · Claro · LTE$/m);
    assert.match(text, /^Red: Wi-Fi "Casa" \(-55 dBm\)$/m);
    assert.match(text, /^Memoria: 4\.0 GB de 8\.0 GB \(50%\)$/m);
    assert.match(text, /^Almacenamiento: 48\.0 GB de 128\.0 GB \(38%\)$/m);
    assert.match(text, /^App en primer plano: WhatsApp \(com\.whatsapp\)$/m);
    assert.match(text, /Más usadas hoy:\n  - WhatsApp: 42 min\n  - Chrome: 1 h 5 min/);
    // phone-dashboard T3: the largest apps with their cache, newest contract.
    assert.match(text, /Apps que más ocupan:\n  - WhatsApp: 2\.0 GB \(caché 1\.0 GB\)\n  - Chrome: 512\.0 MB/);
});

test("formatPhoneStatus handles missing data and offline phones", () => {
    assert.equal(formatPhoneStatus({ latest: null }), "Sin datos del teléfono todavía.");
    assert.equal(formatPhoneStatus(null), "Sin datos del teléfono todavía.");

    const offline = formatPhoneStatus(
        {
            online: false,
            lastSeenAt: "2026-11-24T11:50:00.000Z",
            latest: {
                receivedAt: "2026-11-24T11:50:00.000Z",
                battery: { percent: 40, charging: false },
                network: { kind: "mobile" },
            },
        },
        Date.parse("2026-11-24T12:00:00.000Z"),
    );
    assert.match(offline, /^Teléfono: sin conexión \(visto hace 10 min\)$/m);
    assert.match(offline, /^Batería: 40%$/m);
    assert.match(offline, /^Red: datos móviles$/m);
    assert.doesNotMatch(offline, /Señal:/);
    assert.doesNotMatch(offline, /Memoria:/);
});

test("desk ask polls a forwarded turn and reports each terminal state", async () => {
    let polls = 0;
    const done = await waitForDeskTurn({
        id: "dst-0123456789ab",
        budgetMs: 10_000,
        now: () => 0,
        sleep: async () => {},
        getTurn: async () => {
            polls += 1;
            if (polls < 3) return { status: 200, json: { turn: { status: "running" } } };
            return { status: 200, json: { turn: { status: "done", answer: "Abierto." } } };
        },
    });
    assert.equal(done.state, "done");
    assert.equal(polls, 3);

    const failed = await waitForDeskTurn({
        id: "dst-0123456789ab",
        budgetMs: 10_000,
        now: () => 0,
        sleep: async () => {},
        getTurn: async () => ({ status: 200, json: { turn: { status: "failed", error: "falló" } } }),
    });
    assert.equal(failed.state, "failed");

    const cancelled = await waitForDeskTurn({
        id: "dst-0123456789ab",
        budgetMs: 10_000,
        now: () => 0,
        sleep: async () => {},
        getTurn: async () => ({ status: 200, json: { turn: { status: "cancelled" } } }),
    });
    assert.equal(cancelled.state, "cancelled");

    let clock = 0;
    const timedOut = await waitForDeskTurn({
        id: "dst-0123456789ab",
        budgetMs: 5_000,
        now: () => {
            const value = clock;
            clock += 2_000;
            return value;
        },
        sleep: async () => {},
        getTurn: async () => ({ status: 200, json: { turn: { status: "running" } } }),
    });
    assert.equal(timedOut.state, "timeout");
});

test("desk ask formats honest outcomes, including the timeout line", async () => {
    assert.equal(
        formatDeskForwardResult({ state: "done", turn: { answer: "  Listo.  " } }),
        "Listo.",
    );
    assert.match(
        formatDeskForwardResult({ state: "done", turn: { answer: "" } }),
        /sin respuesta/,
    );
    assert.match(
        formatDeskForwardResult({ state: "failed", turn: { error: "x" } }),
        /falló en el escritorio/,
    );
    assert.equal(
        formatDeskForwardResult({ state: "cancelled" }),
        "El pedido se canceló en el escritorio.",
    );
    assert.equal(
        formatDeskForwardResult({ state: "timeout" }),
        "Enviado. Sigue en el panel del escritorio.",
    );
    assert.match(formatDeskForwardResult({ state: "lost" }), /ya no está disponible/);
});

test("formatCommandResult reports each terminal state", () => {
    assert.equal(
        formatCommandResult({ state: "done", result: { message: "WhatsApp abierto" } }),
        "Listo: WhatsApp abierto",
    );
    assert.equal(
        formatCommandResult({ state: "done", result: { text: "pantalla" } }),
        "pantalla",
    );
    assert.equal(formatCommandResult({ state: "done", result: null }), "Listo.");
    assert.equal(
        formatCommandResult({ state: "failed", error: "no node matched" }),
        "El teléfono falló: no node matched",
    );
    assert.match(formatCommandResult({ state: "expired" }), /expiró/);
    assert.match(
        formatCommandResult({ state: "delivered" }),
        /El teléfono no respondió: ¿está activo el control desde la PC\?/,
    );
    assert.match(formatCommandResult(null), /El teléfono no respondió/);
});

test("formatCommandResult surfaces a settings fallback", () => {
    // phone-dashboard T7: the optimization playbook keys on this token to use
    // `settings storage` when the phone has no Device Care.
    assert.equal(
        formatCommandResult({
            state: "done",
            result: {
                message: "Ajustes de almacenamiento abiertos (sin Cuidado del dispositivo)",
                fallback: true,
            },
        }),
        "Listo: Ajustes de almacenamiento abiertos (sin Cuidado del dispositivo) (fallback: true)",
    );
    assert.equal(
        formatCommandResult({
            state: "done",
            result: { message: "Cuidado del dispositivo abierto" },
        }),
        "Listo: Cuidado del dispositivo abierto",
    );
});

test("formatCommandList prints recent commands and failures", () => {
    assert.equal(formatCommandList([]), "No hay comandos.");
    assert.equal(formatCommandList(null), "No hay comandos.");

    const text = formatCommandList([
        {
            id: "phc-aaaaaaaaaaaa",
            state: "done",
            type: "screen",
            createdAt: "2026-11-24T12:00:00.000Z",
        },
        {
            id: "phc-bbbbbbbbbbbb",
            state: "failed",
            type: "tap",
            createdAt: "2026-11-24T12:01:00.000Z",
            error: "no node matched",
        },
    ]);
    assert.match(text, /^Comandos recientes \(2\):$/m);
    assert.match(text, /phc-aaaaaaaaaaaa\s+done\s+screen\s+2026-11-24T12:00:00\.000Z/);
    assert.match(text, /phc-bbbbbbbbbbbb\s+failed\s+tap\s+2026-11-24T12:01:00\.000Z — no node matched/);
});

// --- calendar CLI (phone-calendar, T1) -------------------------------------

test("parseArgs handles the calendar subcommands and their options", () => {
    assert.deepEqual(parseArgs(["calendar"]), {
        command: "calendar",
        action: "agenda",
        days: 7,
        json: false,
    });
    assert.deepEqual(parseArgs(["calendar", "agenda", "--days", "3", "--json"]), {
        command: "calendar",
        action: "agenda",
        days: 3,
        json: true,
    });
    // "agenda" is optional before flags.
    assert.deepEqual(parseArgs(["calendar", "--days", "3"]), {
        command: "calendar",
        action: "agenda",
        days: 3,
        json: false,
    });
    assert.deepEqual(parseArgs(["calendar", "free"]), {
        command: "calendar",
        action: "free",
        days: 7,
        min: 30,
    });
    assert.deepEqual(parseArgs(["calendar", "free", "--days", "2", "--min", "60"]), {
        command: "calendar",
        action: "free",
        days: 2,
        min: 60,
    });
    assert.deepEqual(parseArgs(["calendar", "proposals"]), {
        command: "calendar",
        action: "proposals",
    });

    assert.deepEqual(
        parseArgs([
            "calendar", "propose",
            "--title", "Almuerzo con Ana",
            "--start", "2026-11-25T13:00:00-03:00",
            "--end", "2026-11-25T14:00:00-03:00",
            "--all-day",
            "--location", "Centro",
            "--notes", "Llevar el informe",
        ]),
        {
            command: "calendar",
            action: "propose",
            title: "Almuerzo con Ana",
            start: "2026-11-25T13:00:00-03:00",
            end: "2026-11-25T14:00:00-03:00",
            allDay: true,
            location: "Centro",
            notes: "Llevar el informe",
        },
    );
});

test("parseArgs rejects invalid calendar commands and options", () => {
    for (const argv of [
        ["calendar", "what"],
        ["calendar", "agenda", "--days", "0"],
        ["calendar", "agenda", "--days", "31"],
        ["calendar", "agenda", "--bogus"],
        ["calendar", "free", "--min", "0"],
        ["calendar", "free", "--min", "1441"],
        ["calendar", "proposals", "extra"],
        ["calendar", "propose"],
        ["calendar", "propose", "--title", "x"],
        ["calendar", "propose", "--title", "x", "--start", "mañana"],
        ["calendar", "propose", "--title", "x", "--start", "2026-11-25T13:00:00Z", "--end", "nope"],
        ["calendar", "propose", "--title", "x", "--start", "2026-11-25T13:00:00Z", "--bogus"],
    ]) {
        const parsed = parseArgs(argv);
        assert.equal(parsed.command, "help", argv.join(" "));
        assert.ok(parsed.error, argv.join(" "));
    }
});

test("agenda formatter groups by local day and flags conflicts", () => {
    const text = formatCalendarAgenda({
        capturedAt: "2026-11-24T12:00:00.000Z",
        tzOffsetMinutes: -180,
        calendars: [{ id: "cal-1", name: "Personal" }],
        events: [
            {
                id: "ev-1",
                calendarId: "cal-1",
                title: "Reunión",
                start: "2026-11-24T13:00:00.000Z",
                end: "2026-11-24T14:00:00.000Z",
                allDay: false,
                location: "Oficina",
            },
            {
                id: "ev-2",
                calendarId: "cal-1",
                title: "Almuerzo",
                start: "2026-11-24T13:30:00.000Z",
                end: "2026-11-24T14:30:00.000Z",
                allDay: false,
                location: "",
            },
            {
                id: "ev-3",
                calendarId: "cal-1",
                title: "Feriado",
                start: "2026-11-25T03:00:00.000Z",
                end: "2026-11-26T03:00:00.000Z",
                allDay: true,
                location: "",
            },
        ],
        conflicts: [{
            a: { id: "ev-1", title: "Reunión", start: "2026-11-24T13:00:00.000Z", end: "2026-11-24T14:00:00.000Z" },
            b: { id: "ev-2", title: "Almuerzo", start: "2026-11-24T13:30:00.000Z", end: "2026-11-24T14:30:00.000Z" },
            start: "2026-11-24T13:30:00.000Z",
            end: "2026-11-24T14:00:00.000Z",
        }],
    });

    const lines = text.split("\n");
    assert.equal(lines[0], "Agenda: 3 eventos (capturada mar 24 nov 09:00)");
    assert.ok(lines.includes("mar 24 nov"));
    assert.ok(lines.includes("mié 25 nov"));
    assert.ok(lines.some((line) => line.includes("10:00-11:00") && line.includes("Reunión")));
    assert.ok(lines.some((line) => line.includes("Reunión") && line.includes("(conflicto)")));
    assert.ok(lines.some((line) => line.includes("todo el día") && line.includes("Feriado")));
    assert.ok(lines.some((line) => line.startsWith("Conflictos: 1")));
    assert.ok(lines.some((line) => line.includes('"Reunión"') && line.includes('"Almuerzo"')));

    assert.match(
        formatCalendarAgenda({ capturedAt: null }),
        /Sin datos del calendario todavía/,
    );
    assert.match(
        formatCalendarAgenda({ capturedAt: "2026-11-24T12:00:00.000Z", events: [], conflicts: [] }),
        /No hay eventos en el rango\./,
    );
});

test("free formatter shows slots per day and the no-snapshot message", () => {
    const text = formatCalendarFree({
        from: "2026-11-24T11:00:00.000Z",
        to: "2026-11-24T23:00:00.000Z",
        minMinutes: 30,
        tzOffsetMinutes: -180,
        hasSnapshot: true,
        slots: [
            { start: "2026-11-24T11:00:00.000Z", end: "2026-11-24T13:00:00.000Z", minutes: 120 },
            { start: "2026-11-24T14:30:00.000Z", end: "2026-11-24T23:00:00.000Z", minutes: 510 },
        ],
    });
    assert.match(text, /^Espacios libres \(mínimo 30 min\):$/m);
    assert.ok(text.includes("mar 24 nov"));
    assert.ok(text.includes("08:00-10:00 (2 h)"));
    assert.ok(text.includes("11:30-20:00 (8 h 30 min)"));

    assert.match(formatCalendarFree({ hasSnapshot: false }), /Sin datos del calendario todavía/);
    assert.match(
        formatCalendarFree({ hasSnapshot: true, minMinutes: 30, slots: [] }),
        /No hay espacios libres en el rango\./,
    );
});

test("proposal formatters show the pending state, conflicts and status labels", () => {
    const created = formatProposalCreated({
        tzOffsetMinutes: -180,
        proposal: {
            id: "phr-aaaaaaaaaaaa",
            title: "Almuerzo",
            start: "2026-11-24T13:30:00.000Z",
            end: "2026-11-24T14:30:00.000Z",
            allDay: false,
            location: "Centro",
            status: "pending",
            conflicts: [{
                title: "Reunión",
                start: "2026-11-24T13:00:00.000Z",
                end: "2026-11-24T14:00:00.000Z",
            }],
        },
    });
    assert.ok(created.includes("Propuesta creada: phr-aaaaaaaaaaaa"));
    assert.ok(created.includes("10:30-11:30"));
    assert.ok(created.includes("pendiente"));
    assert.ok(created.includes("apruebas en el teléfono"));
    assert.ok(created.includes('Conflictos: 1'));
    assert.ok(created.includes('"Reunión"'));

    const list = formatCalendarProposals({
        tzOffsetMinutes: -180,
        proposals: [
            {
                id: "phr-aaaaaaaaaaaa",
                title: "Almuerzo",
                start: "2026-11-24T13:30:00.000Z",
                end: "2026-11-24T14:30:00.000Z",
                allDay: false,
                status: "pending",
                conflicts: [{ title: "Reunión", start: "2026-11-24T13:00:00.000Z", end: "2026-11-24T14:00:00.000Z" }],
            },
            {
                id: "phr-bbbbbbbbbbbb",
                title: "Revisión",
                start: "2026-11-25T13:00:00.000Z",
                end: "2026-11-25T14:00:00.000Z",
                allDay: false,
                status: "approved",
                conflicts: [],
            },
        ],
    });
    assert.match(list, /^Propuestas \(2\):$/m);
    assert.ok(list.includes("pendiente"));
    assert.ok(list.includes("aprobada"));
    assert.ok(list.includes("(1 conflicto)"));

    assert.equal(formatCalendarProposals({ proposals: [] }), "No hay propuestas.");
});

// --- health CLI (phone-health, T1) ----------------------------------------

test("parseArgs handles health summary, sources, refresh and adb", () => {
    assert.deepEqual(parseArgs(["health"]), {
        command: "health",
        action: "summary",
        days: 7,
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "summary", "--days", "30", "--json"]), {
        command: "health",
        action: "summary",
        days: 30,
        json: true,
    });
    assert.deepEqual(parseArgs(["health", "--days", "3"]), {
        command: "health",
        action: "summary",
        days: 3,
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "sources"]), {
        command: "health",
        action: "sources",
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "refresh", "--wait"]), {
        command: "health",
        action: "refresh",
        wait: true,
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "adb"]), {
        command: "health",
        action: "adb",
        adbAction: "status",
    });
    assert.deepEqual(parseArgs(["health", "adb", "pair", "192.168.1.50:37123", "123456"]), {
        command: "health",
        action: "adb",
        adbAction: "pair",
        hostPort: "192.168.1.50:37123",
        code: "123456",
    });
    assert.deepEqual(parseArgs(["health", "adb", "connect", "100.101.1.2:41000"]), {
        command: "health",
        action: "adb",
        adbAction: "connect",
        hostPort: "100.101.1.2:41000",
    });
});

test("parseArgs rejects malformed health commands", () => {
    for (const argv of [
        ["health", "summary", "--days", "0"],
        ["health", "summary", "--days", "500"],
        ["health", "summary", "--nope"],
        ["health", "sources", "extra"],
        ["health", "refresh", "--nope"],
        ["health", "adb", "pair", "192.168.1.50:37123"],
        ["health", "adb", "pair", "not-a-host", "123456"],
        ["health", "adb", "pair", "192.168.1.50:37123", "12ab"],
        ["health", "adb", "connect"],
        ["health", "adb", "connect", "bad host:1"],
        ["health", "adb", "unknown"],
        ["health", "unknown"],
    ]) {
        const parsed = parseArgs(argv);
        assert.equal(parsed.command, "help", argv.join(" "));
        assert.ok(parsed.error, argv.join(" "));
    }
});

test("formatHealthSummary renders days with units and goals", () => {
    const payload = {
        rangeDays: 7,
        tzOffsetMinutes: -180,
        days: [
            { date: "2026-11-23", metrics: {}, sources: {}, capturedAt: null },
            {
                date: "2026-11-24",
                metrics: {
                    steps: 2444,
                    stepsGoal: 10000,
                    sleepMinutes: 509,
                    heartRateBpm: 72,
                    exerciseMinutes: 15,
                    exerciseGoalMinutes: 30,
                    waterMl: 2000,
                    waterGoalMl: 3000,
                    stress: 35,
                    stressLabel: "bajo",
                    weightKg: 75.5,
                    screenTimeMinutes: 200,
                    unlocks: 40,
                },
                sources: { steps: "huawei_health" },
                capturedAt: "2026-11-24T10:00:00.000Z",
            },
        ],
        latest: null,
    };
    const text = formatHealthSummary(payload, Date.parse("2026-11-24T15:00:00.000Z"));
    assert.match(text, /^Salud \(7 días\):$/m);
    assert.match(text, /^Hoy \(2026-11-24\)$/m);
    assert.ok(text.includes("Pasos: 2,444 de 10,000"));
    assert.ok(text.includes("Sueño: 8 h 29 min"));
    assert.ok(text.includes("Frecuencia cardíaca: 72 lpm"));
    assert.ok(text.includes("Ejercicio: 15 min de 30 min"));
    assert.ok(text.includes("Agua: 2,000 de 3,000 ml"));
    assert.ok(text.includes("Estrés: 35 (bajo)"));
    assert.ok(text.includes("Peso: 75.5 kg"));
    assert.ok(text.includes("Pantalla: 3 h 20 min · 40 desbloqueos"));

    assert.equal(
        formatHealthSummary({ days: [] }),
        "Sin datos de salud todavía. Ejecuta: idupi-phone health refresh",
    );
    assert.deepEqual(formatHealthMetrics({}), []);
});

test("formatHealthSources lists sources and installed apps", () => {
    const text = formatHealthSources({
        sources: [
            { id: "huawei_health", label: "Huawei Health", lastCaptureAt: "2026-11-24T10:00:00.000Z" },
            { id: "health_connect", label: "Health Connect", lastCaptureAt: null },
        ],
        installedApps: [
            { packageName: "com.huawei.health", label: "Huawei Health", route: "hidden_display" },
        ],
    });
    assert.match(text, /^Fuentes de salud:$/m);
    assert.ok(text.includes("huawei_health (Huawei Health): última captura"));
    assert.ok(text.includes("health_connect (Health Connect): sin datos"));
    assert.ok(text.includes("com.huawei.health — Huawei Health (hidden_display)"));
});

test("formatHealthRefresh and formatHealthAdb summarize the PC state", () => {
    const refresh = formatHealthRefresh({
        id: "hgj-0123456789ab",
        status: "done",
        results: [{ source: "huawei_health", ok: true, metrics: 8, sourceApp: "com.huawei.health" }],
    });
    assert.ok(refresh.includes("Actualización de salud: listo"));
    assert.ok(refresh.includes("huawei_health: 8 métricas (com.huawei.health)"));

    const adb = formatHealthAdb({
        adb: { path: "C:\\sdk\\adb.exe", found: true },
        scrcpy: { path: "C:\\tools\\scrcpy.exe", found: true, version: "5.0.1" },
        connected: true,
        serial: "192.168.1.50:37123",
        via: "cached",
        targets: [{ serial: "192.168.1.50:37123", network: "lan", model: "SM-S928B" }],
    });
    assert.ok(adb.includes("ADB: encontrado"));
    assert.ok(adb.includes("scrcpy: 5.0.1"));
    assert.ok(adb.includes("Conexión: 192.168.1.50:37123 (cached)"));
    assert.ok(adb.includes("192.168.1.50:37123 · lan · SM-S928B"));
});


// --- health digest CLI (phone-health, T3) ---------------------------------

test("parseArgs handles health digest with and without --refresh", () => {
    assert.deepEqual(parseArgs(["health", "digest"]), {
        command: "health",
        action: "digest",
        refresh: false,
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "digest", "--refresh"]), {
        command: "health",
        action: "digest",
        refresh: true,
        json: false,
    });
    assert.deepEqual(parseArgs(["health", "digest", "--refresh", "--json"]), {
        command: "health",
        action: "digest",
        refresh: true,
        json: true,
    });
    const malformed = parseArgs(["health", "digest", "--nope"]);
    assert.equal(malformed.command, "help");
    assert.ok(malformed.error);
});

test("formatHealthDigest renders the card and the medical footer", () => {
    const text = formatHealthDigest({
        date: "2026-11-24",
        status: "ready",
        summary: "Hoy caminaste más que el resto de la semana.",
        highlights: ["Pasos sobre el promedio"],
        recommendations: ["Camina después de almuerzo"],
        agendaNotes: ["Mañana tienes tres reuniones"],
        available: true,
    });
    assert.match(text, /^Resumen de salud \(2026-11-24\): listo$/m);
    assert.ok(text.includes("Hoy caminaste más que el resto de la semana."));
    assert.ok(text.includes("Destacados:"));
    assert.ok(text.includes("Recomendaciones:"));
    assert.ok(text.includes("Agenda:"));
    assert.match(text, /No es consejo médico\.$/);

    const analyzing = formatHealthDigest({ status: "analyzing", date: "2026-11-24" });
    assert.ok(analyzing.includes("analizando"));
    assert.ok(analyzing.includes("todavía está escribiendo"));

    const failed = formatHealthDigest({
        status: "failed",
        date: "2026-11-24",
        error: "agent timed out",
        available: true,
    });
    assert.ok(failed.includes("falló"));
    assert.ok(failed.includes("Error: agent timed out"));

    const noData = formatHealthDigest({
        status: "ready",
        date: "2026-11-24",
        summary: "",
        available: false,
    });
    assert.ok(noData.includes("Sin datos de salud todavía"));
});

test("formatHealthSources lists future sources", () => {
    const text = formatHealthSources({
        sources: [],
        installedApps: [],
        futureSources: [{
            id: "huawei_health_kit",
            label: "Huawei Health Kit",
            enabled: false,
            configured: true,
            reason: "registered_but_disabled",
        }],
    });
    assert.ok(text.includes("Fuentes futuras:"));
    assert.ok(text.includes("huawei_health_kit (Huawei Health Kit): deshabilitada"));
});

// --- approvals CLI (phone-approvals, T1) ----------------------------------

test("parseArgs handles the approvals command with and without --json", () => {
    assert.deepEqual(parseArgs(["approvals"]), { command: "approvals", json: false });
    assert.deepEqual(parseArgs(["approvals", "--json"]), { command: "approvals", json: true });
    assert.equal(parseArgs(["approvals", "extra"]).command, "help");
    assert.ok(parseArgs(["approvals", "extra"]).error);
    assert.equal(parseArgs(["approvals", "--nope"]).command, "help");
});

test("formatApprovalWait explains the reason and the remaining minutes", () => {
    const nowMs = Date.parse("2026-11-24T12:00:00.000Z");
    assert.equal(
        formatApprovalWait(
            {
                approvalReason: "risky_text",
                approvalTarget: "Enviar",
                approvalExpiresAt: "2026-11-24T12:10:00.000Z",
            },
            nowMs,
        ),
        'Esperando tu aprobación en el teléfono (toque en "Enviar", vence en 10 min)…',
    );
    assert.match(
        formatApprovalWait(
            { approvalReason: "type_submit", approvalExpiresAt: "2026-11-24T12:05:00.000Z" },
            nowMs,
        ),
        /envío de texto, vence en 5 min/,
    );
    assert.match(
        formatApprovalWait({ approvalReason: "sensitive_app" }, nowMs),
        /acción en una app sensible, vence en 10 min/,
    );
    assert.match(
        formatApprovalWait(
            {
                approvalReason: "phone_detected_risky_target",
                approvalTarget: "Pagar",
                approvalExpiresAt: "2026-11-24T12:10:00.000Z",
            },
            nowMs,
        ),
        /toque en "Pagar"/,
    );
    // A stale timestamp still shows a minimum of one minute.
    assert.match(
        formatApprovalWait(
            { approvalReason: "risky_text", approvalExpiresAt: "2026-11-24T11:00:00.000Z" },
            nowMs,
        ),
        /vence en 1 min/,
    );
});

test("shell approvals print their own Spanish reason labels", () => {
    const nowMs = Date.parse("2026-11-24T12:00:00.000Z");
    assert.match(
        formatApprovalWait({ approvalReason: "shell_optimization" }, nowMs),
        /optimización del teléfono/,
    );
    assert.match(
        formatApprovalWait({ approvalReason: "shell_destructive" }, nowMs),
        /acción destructiva de la shell/,
    );
    assert.match(
        formatApprovalWait({ approvalReason: "shell_plan" }, nowMs),
        /plan de optimización/,
    );

    const list = formatApprovals(
        {
            approvals: [{
                id: "apr-shellplan123",
                state: "pending",
                command: {
                    type: "shell",
                    args: { action: "batch", steps: [{ action: "trim-caches" }] },
                },
                reason: "shell_plan",
                target: null,
                expiresAt: "2026-11-24T12:10:00.000Z",
            }],
        },
        nowMs,
    );
    assert.ok(list.includes("plan de optimización"));
    assert.ok(list.includes("vence en 10 min"));
});

test("formatApprovals lists pending approvals with their target and reason", () => {
    assert.equal(formatApprovals({ approvals: [] }), "No hay aprobaciones pendientes.");
    assert.equal(formatApprovals(null), "No hay aprobaciones pendientes.");

    const text = formatApprovals(
        {
            approvals: [
                {
                    id: "apr-aaaaaaaaaaaa",
                    state: "pending",
                    command: { type: "tap", args: { text: "Enviar" } },
                    reason: "risky_text",
                    target: "Enviar",
                    foregroundApp: { packageName: "com.whatsapp", label: "WhatsApp" },
                    expiresAt: "2026-11-24T12:10:00.000Z",
                },
                {
                    id: "apr-bbbbbbbbbbbb",
                    state: "pending",
                    command: { type: "type", args: { text: "hola", submit: true } },
                    reason: "type_submit",
                    target: null,
                    expiresAt: "2026-11-24T12:08:00.000Z",
                },
            ],
        },
        Date.parse("2026-11-24T12:00:00.000Z"),
    );
    assert.match(text, /^Aprobaciones pendientes \(2\):$/m);
    assert.ok(text.includes("apr-aaaaaaaaaaaa"));
    assert.ok(text.includes('tap "Enviar"'));
    assert.ok(text.includes("WhatsApp (com.whatsapp)"));
    assert.ok(text.includes("vence en 10 min"));
    assert.ok(text.includes("apr-bbbbbbbbbbbb"));
    assert.ok(text.includes("envío de texto"));
});

test("a rejected or expired approval prints a clear Spanish result", () => {
    assert.equal(
        failureMessage({ state: "failed", error: "APPROVAL_REJECTED" }),
        "Rechazado en el teléfono.",
    );
    assert.equal(
        failureMessage({ state: "failed", error: "APPROVAL_EXPIRED" }),
        "La aprobación venció; no se hizo nada.",
    );
    assert.equal(
        formatCommandResult({ state: "failed", error: "APPROVAL_REJECTED" }),
        "Rechazado en el teléfono.",
    );
    assert.equal(
        formatCommandResult({ state: "failed", error: "APPROVAL_EXPIRED" }),
        "La aprobación venció; no se hizo nada.",
    );
    assert.equal(
        failureMessage({ state: "failed", error: "no node matched" }),
        "El teléfono falló: no node matched",
    );
});

test("parseArgs handles the direct system device-control surface", () => {
    assert.deepEqual(parseArgs(["system", "state"]), { command: "system", action: "state" });
    assert.deepEqual(parseArgs(["system", "torch", "on"]), {
        command: "system",
        action: "torch",
        value: "on",
    });
    assert.deepEqual(parseArgs(["system", "volume", "media", "60"]), {
        command: "system",
        action: "volume",
        stream: "media",
        value: "60",
    });
    assert.deepEqual(parseArgs(["system", "volume", "ring", "mute"]), {
        command: "system",
        action: "volume",
        stream: "ring",
        value: "mute",
    });
    assert.deepEqual(parseArgs(["system", "ringer", "vibrate"]), {
        command: "system",
        action: "ringer",
        value: "vibrate",
    });
    assert.deepEqual(parseArgs(["system", "media", "play_pause"]), {
        command: "system",
        action: "media",
        value: "play_pause",
    });
    assert.deepEqual(parseArgs(["system", "open-url", "https://maps.google.com/?q=cafe"]), {
        command: "system",
        action: "open-url",
        value: "https://maps.google.com/?q=cafe",
    });
    assert.deepEqual(parseArgs(["system", "alarm", "07:30", "--label", "Despertar", "temprano"]), {
        command: "system",
        action: "alarm",
        value: "07:30",
        label: "Despertar temprano",
    });
    assert.deepEqual(parseArgs(["system", "timer", "300", "--label", "Pasta"]), {
        command: "system",
        action: "timer",
        value: "300",
        label: "Pasta",
    });
    assert.deepEqual(parseArgs(["system", "alarm", "07:30"]), {
        command: "system",
        action: "alarm",
        value: "07:30",
    });
    assert.deepEqual(parseArgs(["system", "brightness", "auto"]), {
        command: "system",
        action: "brightness",
        value: "auto",
    });
    assert.deepEqual(parseArgs(["system", "wifi", "off"]), {
        command: "system",
        action: "wifi",
        value: "off",
    });
    assert.deepEqual(parseArgs(["system", "dnd", "priority"]), {
        command: "system",
        action: "dnd",
        value: "priority",
    });
    assert.deepEqual(parseArgs(["system", "dark-mode", "auto"]), {
        command: "system",
        action: "dark-mode",
        value: "auto",
    });

    assert.deepEqual(actionFor(parseArgs(["system", "volume", "media", "45"])), {
        type: "system",
        args: { action: "volume", stream: "media", value: "45" },
    });
    assert.deepEqual(actionFor(parseArgs(["system", "alarm", "07:30", "--label", "Gym"])), {
        type: "system",
        args: { action: "alarm", value: "07:30", label: "Gym" },
    });
    assert.deepEqual(actionFor(parseArgs(["system", "state"])), {
        type: "system",
        args: { action: "state" },
    });

    for (const argv of [
        ["system"],
        ["system", "unknown"],
        ["system", "state", "extra"],
        ["system", "torch"],
        ["system", "torch", "blink"],
        ["system", "volume", "media"],
        ["system", "volume", "system", "50"],
        ["system", "volume", "media", "150"],
        ["system", "ringer", "loud"],
        ["system", "media", "rewind"],
        ["system", "open-url", "javascript:alert(1)"],
        ["system", "open-url", "content://sms/inbox"],
        ["system", "alarm", "25:00"],
        ["system", "timer", "0"],
        ["system", "wifi", "maybe"],
        ["system", "brightness", "101"],
        ["system", "dnd", "silent"],
        ["system", "dark-mode", "midnight"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("media parses the list filters and pull ids", () => {
    assert.deepEqual(parseArgs(["media"]), {
        command: "media",
        action: "list",
        app: "all",
    });
    assert.deepEqual(
        parseArgs(["media", "list", "--app", "whatsapp", "--since", "240", "--limit", "12"]),
        { command: "media", action: "list", app: "whatsapp", since: 240, limit: 12 },
    );
    assert.deepEqual(parseArgs(["media", "list", "--since", "2h"]), {
        command: "media",
        action: "list",
        app: "all",
        since: 120,
    });
    assert.deepEqual(parseArgs(["media", "list", "--since", "30m"]), {
        command: "media",
        action: "list",
        app: "all",
        since: 30,
    });
    assert.deepEqual(parseArgs(["media", "pull", "12", "13", "12"]), {
        command: "media",
        action: "pull",
        ids: ["12", "13"],
    });
    assert.deepEqual(actionFor(parseArgs(["media", "list", "--app", "camera"])), {
        type: "media",
        args: { action: "list", app: "camera" },
    });
    assert.deepEqual(actionFor(parseArgs(["media", "pull", "7"])), {
        type: "media",
        args: { action: "pull", ids: ["7"] },
    });

    for (const argv of [
        ["media", "list", "--app", "gallery"],
        ["media", "list", "--since", "0"],
        ["media", "list", "--since", "abc"],
        ["media", "list", "--limit", "61"],
        ["media", "pull"],
        ["media", "pull", "abc"],
        ["media", "pull", "-1"],
        ["media", "unknown"],
    ]) {
        assert.equal(parseArgs(argv).command, "help", JSON.stringify(argv));
        assert.ok(parseArgs(argv).error, JSON.stringify(argv));
    }
});

test("media formatting prints ids, sizes and dates, and the local pull paths", () => {
    const list = formatMediaList({
        images: [
            { id: "12", name: "IMG-1.jpg", size: 2048, takenAt: "2026-12-04T10:00:00Z" },
            { id: "9", name: "IMG-2.jpg", size: 10, takenAt: "2026-12-03T09:00:00Z" },
        ],
    });
    assert.match(list, /Imágenes \(2\)/);
    assert.match(list, /12/);
    assert.match(list, /IMG-1\.jpg/);
    assert.match(list, /2\.0 KB/);
    assert.equal(formatMediaList({ images: [] }), "No hay imágenes con ese filtro.");

    const pull = formatMediaPull({
        uploaded: [
            { id: "12", path: "C:\idupi\media\phc-0123456789ab\a.jpg", size: 2048 },
        ],
        failed: [{ id: "9", error: "no encontrada" }],
    });
    assert.match(pull, /Imágenes en la PC: 1 de 2/);
    assert.match(pull, /a\.jpg/);
    assert.match(pull, /9 — no encontrada/);
    assert.equal(formatMediaPull({ uploaded: [], failed: [] }), "Imágenes en la PC: 0 de 0.");
});
