// Tests for the phone command risk classifier (phone-approvals, T1).
//
// The classifier is pure: the same command plus the foreground package always
// answers the same gate. Reading and navigation must stay free; outbound or
// irreversible actions run only after the owner approves on the phone.
//
// Run (from repo root):
//   node --test idupi-server/test/phone-risk.test.mjs

import test from "node:test";
import assert from "node:assert/strict";

import {
    RISK_KINDS,
    RISK_REASONS,
    classifyCommand,
    isDataWipeText,
    isMessagingPackage,
    isMoneyPackage,
    isRiskyText,
    isSensitivePackage,
    riskyTextCategory,
} from "../lib/phone-risk.mjs";

test("reading, waiting and navigation commands are never gated", () => {
    const free = [
        { type: "screen", args: {} },
        { type: "status", args: {} },
        { type: "scroll", args: { direction: "down" } },
        { type: "global", args: { action: "back" } },
        { type: "global", args: { action: "quick_settings" } },
        { type: "open", args: { app: "com.whatsapp" } },
        { type: "wait", args: { ms: 250 } },
        // phone-dashboard T7: opening one of the fixed settings screens is
        // navigation, like `open`; nothing is written by the intent itself.
        { type: "settings", args: { screen: "device-care" } },
        { type: "settings", args: { screen: "storage" } },
        { type: "settings", args: { screen: "battery" } },
        { type: "settings", args: { screen: "apps" } },
        { type: "settings", args: { screen: "app", package: "com.whatsapp" } },
        // alert-actions T1: opening an alert is navigation.
        { type: "open-alert", args: { conversationKey: "whatsapp|Gustavo" } },
        { type: "open-alert", args: { alertId: "inb-1a2b3c4d5e6f" } },
        // agent-direct-actions T4: a contact lookup is a read.
        { type: "contacts", args: { query: "amada", limit: 5 } },
    ];
    for (const command of free) {
        const verdict = classifyCommand(command);
        assert.equal(verdict.gated, false, `${command.type} should be free`);
    }
});

test("a benign tap or type is free even inside a chat app", () => {
    for (const command of [
        { type: "tap", args: { text: "Ana" } },
        { type: "tap", args: { text: "Buscar" } },
        { type: "long_press", args: { text: "Mensaje" } },
        { type: "type", args: { text: "hola" } },
    ]) {
        const verdict = classifyCommand(command, { foregroundPackage: "com.whatsapp" });
        assert.equal(verdict.gated, false, JSON.stringify(command));
    }
});

test("risk text matches risky verbs as whole words, ignoring case and accents", () => {
    const risky = [
        "Enviar",
        "ENVIAR",
        "enviár",
        "Enviar ahora",
        "Send",
        "Pagar",
        "pagar la cuenta",
        "Pay",
        "Eliminar chat",
        "Borrar",
        "Delete message",
        "Aprobar",
        "Approve request",
        "Confirmar pago",
        "Confirm",
        "Comprar",
        "Buy now",
        "Transferir",
        "Transfer funds",
        "Publicar",
        "Post",
        "Share",
        "Compartir",
        // phone-dashboard T3: uninstalling an app is irreversible.
        "Desinstalar",
        "desinstala",
        "Uninstall",
        "UNINSTALL",
    ];
    for (const text of risky) {
        assert.equal(isRiskyText(text), true, `"${text}" should be risky`);
    }

    const free = [
        "Reenviar",
        "Pagaré mañana",
        "Repayment",
        "Aceptar",
        "Responder",
        "Cancelar",
        "Desinstalado",
        "",
        null,
        undefined,
        42,
    ];
    for (const text of free) {
        assert.equal(isRiskyText(text), false, `${String(text)} should be free`);
    }
});

test("tap and long-press on risky text are gated with the text as target", () => {
    for (const type of ["tap", "long_press"]) {
        const verdict = classifyCommand({ type, args: { text: "Enviar" } });
        assert.deepEqual(verdict, {
            gated: true,
            reason: "risky_text",
            target: "Enviar",
            category: "message",
        });
    }
});

test("type with submit is gated even when the text is benign", () => {
    assert.deepEqual(classifyCommand({ type: "type", args: { text: "hola", submit: true } }), {
        gated: true,
        reason: "type_submit",
        category: "message",
    });
    assert.equal(
        classifyCommand({ type: "type", args: { text: "hola", submit: false } }).gated,
        false,
    );
});

test("id and coordinate taps are gated while a sensitive app is in front", () => {
    const byId = classifyCommand(
        { type: "tap", args: { id: "com.whatsapp:id/send" } },
        { foregroundPackage: "com.whatsapp" },
    );
    assert.deepEqual(byId, {
        gated: true,
        reason: "sensitive_app",
        target: "com.whatsapp:id/send",
        category: "message",
    });

    const byXY = classifyCommand(
        { type: "long_press", args: { x: 900, y: 2100 } },
        { foregroundPackage: "com.paypal.android.p2pmobile" },
    );
    assert.deepEqual(byXY, {
        gated: true,
        reason: "sensitive_app",
        target: "900,2100",
        category: "money",
    });

    // Composing text without submit stays free even inside a chat app.
    assert.equal(
        classifyCommand(
            { type: "type", args: { text: "te transfiero" } },
            { foregroundPackage: "com.whatsapp" },
        ).gated,
        false,
    );
});

test("id and coordinate taps stay free without a sensitive foreground app", () => {
    for (const command of [
        { type: "tap", args: { id: "com.android.settings:id/ok" } },
        { type: "tap", args: { x: 10, y: 20 } },
        { type: "long_press", args: { x: 10, y: 20 } },
    ]) {
        assert.equal(classifyCommand(command).gated, false, JSON.stringify(command));
        assert.equal(
            classifyCommand(command, { foregroundPackage: "com.android.settings" }).gated,
            false,
        );
    }
});

test("sensitive packages cover messaging, payment, email and banking apps", () => {
    const sensitive = [
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.facebook.orca",
        "com.instagram.android",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "org.thoughtcrime.securesms",
        "com.mercadopago.wallet",
        "com.paypal.android.p2pmobile",
        "cl.santander.santanderchile",
        "cl.bci.sismo.mach",
        "cl.bancoestado.app",
        "com.some.bank.app",
        "ar.com.banconorte",
        "com.example.digitalwallet",
    ];
    for (const packageName of sensitive) {
        assert.equal(isSensitivePackage(packageName), true, `${packageName} should be sensitive`);
    }

    for (const packageName of [
        "com.android.settings",
        "com.spotify.music",
        null,
        "",
    ]) {
        assert.equal(isSensitivePackage(packageName), false, `${String(packageName)} is free`);
    }
});

// --- owner turn categories (phone-bubble, T13) -----------------------------

test("risky verbs carry the category an owner turn uses to decide", () => {
    const cases = {
        message: ["Enviar", "Send", "Enviar ahora", "Compartir", "Share", "Publicar", "Post"],
        money: ["Pagar", "pagar la cuenta", "Pay", "Comprar", "Buy now", "Transferir", "Transfer funds"],
        destructive: [
            "Eliminar chat",
            "Borrar",
            "Delete message",
            "Desinstalar WhatsApp",
            "Uninstall app",
        ],
        confirmation: ["Aprobar", "Approve request", "Confirmar", "Confirm"],
    };
    for (const [category, texts] of Object.entries(cases)) {
        for (const text of texts) {
            assert.equal(riskyTextCategory(text), category, `"${text}" should be ${category}`);
            assert.equal(classifyCommand({ type: "tap", args: { text } }).category, category);
        }
    }
    assert.equal(riskyTextCategory("Reenviar"), null);
    assert.equal(riskyTextCategory("Aceptar"), null);
    assert.equal(riskyTextCategory("Desinstalado"), null);

    // The most restrictive verb wins when a phrase carries two.
    assert.equal(riskyTextCategory("Pagar y confirmar"), "money");
    assert.equal(riskyTextCategory("Eliminar y confirmar"), "destructive");
});

// --- data wipe is destructive and gated (phone-dashboard, T3 + T6) --------

test("clearing data or storage is recognized as a data wipe", () => {
    const wipes = [
        "Borrar datos",
        "BORRAR DATOS",
        "Borrar datos de la app",
        "Borrar los datos",
        "Borrar almacenamiento",
        "borrar el almacenamiento",
        "Eliminar datos",
        "eliminar los datos de la app",
        "Clear data",
        "clear app data",
        "Clear storage",
        "CLEAR STORAGE",
    ];
    for (const text of wipes) {
        assert.equal(isDataWipeText(text), true, `"${text}" should be a data wipe`);
    }

    const safe = [
        "Borrar caché",
        "Borrar cache",
        "Clear cache",
        "Eliminar chat",
        "Borrar",
        "Almacenamiento",
        "Caché 1,2 GB",
        "",
        null,
        undefined,
        42,
    ];
    for (const text of safe) {
        assert.equal(isDataWipeText(text), false, `"${text}" is not a data wipe`);
    }
});

test("a data wipe tap is gated as a destructive step, not a hard block", () => {
    const wipes = [
        "Borrar datos",
        "Borrar los datos",
        "Borrar almacenamiento",
        "Eliminar datos",
        "Clear data",
        "clear app data",
        "Clear storage",
    ];
    for (const type of ["tap", "long_press"]) {
        for (const text of wipes) {
            const verdict = classifyCommand({ type, args: { text } });
            assert.equal(verdict.gated, true, `${type} "${text}" is gated`);
            assert.equal(verdict.category, "destructive", `"${text}" is destructive`);
            assert.equal(verdict.reason, "risky_text", `"${text}" keeps the destructive reason`);
            assert.equal(verdict.riskKind, "data_wipe", `"${text}" carries the data-wipe kind`);
            assert.equal(verdict.target, text);
        }
    }

    // "clear" alone never becomes a risky verb: only the full data-wipe
    // phrase is gated, so an English cache clear stays a free tap.
    const clearCache = classifyCommand({ type: "tap", args: { text: "Clear cache" } });
    assert.equal(clearCache.gated, false);

    // A cache clear keeps its ordinary destructive gate, without the kind.
    const cache = classifyCommand({ type: "tap", args: { text: "Borrar caché" } });
    assert.equal(cache.gated, true);
    assert.equal(cache.category, "destructive");
    assert.equal(cache.riskKind, undefined);
});

test("messaging and money apps are distinguished inside the sensitive set", () => {
    for (const packageName of [
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.facebook.orca",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.google.android.apps.messaging",
        "org.thoughtcrime.securesms",
    ]) {
        assert.equal(isMessagingPackage(packageName), true, `${packageName} is messaging`);
        assert.equal(isMoneyPackage(packageName), false, `${packageName} is not money`);
    }

    for (const packageName of [
        "com.mercadopago.wallet",
        "com.paypal.android.p2pmobile",
        "cl.santander.santanderchile",
        "cl.bancoestado.app",
        "com.some.bank.app",
        "com.example.digitalwallet",
    ]) {
        assert.equal(isMoneyPackage(packageName), true, `${packageName} is money`);
        assert.equal(isMessagingPackage(packageName), false, `${packageName} is not messaging`);
    }

    for (const packageName of ["com.android.settings", "com.spotify.music", "", null]) {
        assert.equal(isMessagingPackage(packageName), false);
        assert.equal(isMoneyPackage(packageName), false);
    }
});

test("a sensitive messaging app is a message step, a bank app is money", () => {
    const messaging = classifyCommand(
        { type: "tap", args: { id: "com.whatsapp:id/send" } },
        { foregroundPackage: "com.whatsapp" },
    );
    assert.equal(messaging.category, "message");

    const banking = classifyCommand(
        { type: "tap", args: { id: "cl.bancoestado.app:id/transfer" } },
        { foregroundPackage: "cl.bancoestado.app" },
    );
    assert.equal(banking.category, "money");
});

test("reply is an outbound message with the type_submit reason", () => {
    const verdict = classifyCommand({
        type: "reply",
        args: { conversationKey: "whatsapp|Gustavo", text: "Sí se puede." },
    });
    assert.equal(verdict.gated, true);
    assert.equal(verdict.category, "message");
    assert.equal(verdict.reason, "type_submit");
});

test("message is an outbound message and contacts is a free read (agent-direct-actions T4)", () => {
    const message = classifyCommand({
        type: "message",
        args: { app: "whatsapp", to: "mi cachonín amada", text: "hola" },
    });
    assert.equal(message.gated, true);
    assert.equal(message.category, "message");
    assert.equal(message.reason, RISK_REASONS.typeSubmit);

    const contacts = classifyCommand({ type: "contacts", args: { query: "amada", limit: 5 } });
    assert.equal(contacts.gated, false);
    assert.equal(contacts.reason, "free");
});

// --- typed shell command (phone-shell, T4) --------------------------------

test("shell info, scan and enable are free: reading and undoing change nothing", () => {
    for (const topic of ["storage", "memory", "battery", "packages"]) {
        const verdict = classifyCommand({ type: "shell", args: { action: "info", topic } });
        assert.equal(verdict.gated, false, topic);
        assert.equal(verdict.reason, "free");
    }
    const scan = classifyCommand({ type: "shell", args: { action: "scan" } });
    assert.equal(scan.gated, false);
    assert.equal(scan.reason, "free");
    const enable = classifyCommand({
        type: "shell",
        args: { action: "enable", package: "com.facebook.katana" },
    });
    assert.equal(enable.gated, false);
    assert.equal(enable.reason, "free");
});

test("shell optimization steps are gated as an optimization, not as a message", () => {
    const trims = classifyCommand({ type: "shell", args: { action: "trim-caches" } });
    assert.equal(trims.gated, true);
    assert.equal(trims.category, "optimization");
    assert.equal(trims.reason, RISK_REASONS.shellOptimization);

    const forceStop = classifyCommand({
        type: "shell",
        args: { action: "force-stop", package: "com.whatsapp" },
    });
    assert.equal(forceStop.gated, true);
    assert.equal(forceStop.category, "optimization");
    assert.equal(forceStop.reason, "shell_optimization");
    assert.equal(forceStop.target, "com.whatsapp");

    const background = classifyCommand({
        type: "shell",
        args: { action: "background", package: "com.whatsapp", mode: "ignore" },
    });
    assert.equal(background.gated, true);
    assert.equal(background.category, "optimization");
    assert.equal(background.reason, "shell_optimization");
    assert.equal(background.target, "com.whatsapp");
});

test("shell info processes is free and free-ram/standby are optimization (phone-guardian T3)", () => {
    const info = classifyCommand({
        type: "shell",
        args: { action: "info", topic: "processes" },
    });
    assert.equal(info.gated, false);
    assert.equal(info.reason, "free");

    const freeRam = classifyCommand({
        type: "shell",
        args: { action: "free-ram", packages: ["com.facebook.katana"] },
    });
    assert.equal(freeRam.gated, true);
    assert.equal(freeRam.category, "optimization");
    assert.equal(freeRam.reason, RISK_REASONS.shellOptimization);

    const standby = classifyCommand({
        type: "shell",
        args: { action: "standby", package: "com.facebook.katana", bucket: "restricted" },
    });
    assert.equal(standby.gated, true);
    assert.equal(standby.category, "optimization");
    assert.equal(standby.reason, RISK_REASONS.shellOptimization);
    assert.equal(standby.target, "com.facebook.katana");
});

test("guardian list is free and its changes are optimization (phone-guardian T3)", () => {
    const list = classifyCommand({ type: "guardian", args: { action: "list" } });
    assert.equal(list.gated, false);
    assert.equal(list.reason, "free");

    for (const args of [
        { action: "add", package: "com.facebook.katana", level: "strict" },
        { action: "remove", package: "com.facebook.katana" },
        { action: "run" },
    ]) {
        const verdict = classifyCommand({ type: "guardian", args });
        assert.equal(verdict.gated, true, JSON.stringify(args));
        assert.equal(verdict.category, "optimization", JSON.stringify(args));
        assert.equal(verdict.reason, RISK_REASONS.shellOptimization, JSON.stringify(args));
    }

    // An unknown action never invents a gate.
    assert.equal(
        classifyCommand({ type: "guardian", args: { action: "exec" } }).gated,
        false,
    );
});

test("devices list/scan are free and pair/pin/do are the device category (lan-devices T4)", () => {
    // `set` only labels a device, so it stays free too (home-control T3).
    for (const args of [
        { action: "list" },
        { action: "scan" },
        { action: "set", id: "dev1", room: "Living" },
        { action: "set", id: "dev1", nickname: "Tele grande" },
        // home-control T9: care reads/ranks and explain only read.
        { action: "care", id: "dev1", op: "options" },
        { action: "care", id: "dev1", op: "info" },
        { action: "care", id: "dev1", op: "updates" },
        { action: "explain", id: "dev1", key: "lg.homepromotion" },
        // `volume_get` reads the level; nothing changes.
        { action: "do", id: "dev1", do: { action: "volume_get" } },
    ]) {
        const verdict = classifyCommand({ type: "devices", args });
        assert.equal(verdict.gated, false, JSON.stringify(args));
        assert.equal(verdict.reason, "free", JSON.stringify(args));
    }

    for (const args of [
        { action: "pair", id: "dev1" },
        { action: "pin", id: "dev1", pin: "1A2B3C" },
        { action: "do", id: "dev1", do: { action: "power_off" } },
        { action: "do", id: "dev1", do: { action: "volume_set", value: "15" } },
        { action: "do", id: "dev1", do: { action: "volume_up", value: "5" } },
        { action: "do", id: "dev1", do: { action: "volume_down", value: "4" } },
        // `care optimize` and the apply/revert/adb actions change the device.
        { action: "care", id: "dev1", op: "optimize" },
        { action: "apply", id: "dev1", key: "lg.homepromotion" },
        { action: "revert", id: "dev1", key: "lg.homepromotion" },
        { action: "adb-pair", id: "dev1", port: 37123, code: "123456" },
        { action: "adb-connect", id: "dev1" },
        { action: "adb-shell", id: "dev1", cmd: "getprop ro.build.version.release" },
    ]) {
        const verdict = classifyCommand({ type: "devices", args });
        assert.equal(verdict.gated, true, JSON.stringify(args));
        assert.equal(verdict.category, "device", JSON.stringify(args));
        assert.equal(verdict.reason, RISK_REASONS.deviceControl, JSON.stringify(args));
        assert.equal(verdict.target, "dev1", JSON.stringify(args));
    }

    // An unknown action never invents a gate.
    assert.equal(
        classifyCommand({ type: "devices", args: { action: "exec" } }).gated,
        false,
    );

    // desk-hardening M3: adb-shell always needs its own decision, so it opts
    // out of the owner-turn auto-approval. The other device gates keep it.
    const adbShell = classifyCommand({
        type: "devices",
        args: { action: "adb-shell", id: "dev1", cmd: "getprop ro.build.version.release" },
    });
    assert.equal(adbShell.gated, true);
    assert.equal(adbShell.category, "device");
    assert.equal(adbShell.neverAutoApprove, true);
    for (const action of ["adb-pair", "adb-connect", "pair", "pin", "do"]) {
        const verdict = classifyCommand({ type: "devices", args: { action, id: "dev1" } });
        assert.equal(verdict.neverAutoApprove, undefined, action);
    }
});

test("devices get is free and every Xiaomi do keeps the device category (T5)", () => {
    // Reading sensors changes nothing, like list/scan.
    for (const args of [
        { action: "get", id: "xiaomi:1" },
        { action: "get", id: "xiaomi:1", sensor: "relative-humidity" },
    ]) {
        const verdict = classifyCommand({ type: "devices", args });
        assert.equal(verdict.gated, false, JSON.stringify(args));
        assert.equal(verdict.reason, "free", JSON.stringify(args));
    }

    // Every new Xiaomi do action keeps the existing device approval category:
    // auto-approved inside an owner turn, waiting outside one.
    for (const doAction of [
        "power",
        "mode",
        "fan_level",
        "brightness",
        "target_temperature",
        "action",
    ]) {
        const verdict = classifyCommand({
            type: "devices",
            args: { action: "do", id: "xiaomi:1", do: { action: doAction, value: "1" } },
        });
        assert.equal(verdict.gated, true, doAction);
        assert.equal(verdict.category, "device", doAction);
        assert.equal(verdict.reason, RISK_REASONS.deviceControl, doAction);
        assert.equal(verdict.target, "xiaomi:1", doAction);
    }
});

test("shell disable and uninstall are destructive with their own reason", () => {
    for (const action of ["disable", "uninstall"]) {
        const verdict = classifyCommand({
            type: "shell",
            args: { action, package: "com.facebook.katana" },
        });
        assert.equal(verdict.gated, true, action);
        assert.equal(verdict.category, "destructive", action);
        assert.equal(verdict.reason, "shell_destructive", action);
        assert.equal(verdict.target, "com.facebook.katana", action);
    }
});

test("shell batch is always one gated plan and never a message/optimization", () => {
    const verdict = classifyCommand({
        type: "shell",
        args: {
            action: "batch",
            steps: [{ action: "trim-caches" }, { action: "background", package: "com.x", mode: "ignore" }],
        },
    });
    assert.equal(verdict.gated, true);
    assert.equal(verdict.category, "plan");
    assert.equal(verdict.reason, "shell_plan");
    assert.equal(verdict.riskKind, undefined, "no destructive step, no voice kind");
    // Only `message` and `optimization` are auto-approved in an owner turn.
    assert.notEqual(verdict.category, "optimization");
    assert.notEqual(verdict.category, "message");
});

test("a batch with uninstall or disable carries the destructive risk kind", () => {
    for (const action of ["uninstall", "disable"]) {
        const verdict = classifyCommand({
            type: "shell",
            args: {
                action: "batch",
                steps: [
                    { action: "trim-caches" },
                    { action, package: "com.facebook.katana" },
                ],
            },
        });
        assert.equal(verdict.category, "plan");
        assert.equal(verdict.reason, "shell_plan");
        assert.equal(verdict.riskKind, RISK_KINDS.batchDestructive, action);
    }
});

test("an unknown shell action never invents a gate", () => {
    const verdict = classifyCommand({ type: "shell", args: { action: "exec" } });
    assert.equal(verdict.gated, false);
    assert.equal(verdict.reason, "free");
});

// --- money foreground wins over every text category (phase 2, F1) ---------

const MONEY_APP = "cl.bancoestado.app";

test("a tap on risky text inside a money app is money, not its text category", () => {
    // "Enviar" and "Confirmar" would be message/confirmation outside a bank;
    // inside one they leave the account, so money wins.
    const send = classifyCommand(
        { type: "tap", args: { text: "Enviar" } },
        { foregroundPackage: MONEY_APP },
    );
    assert.deepEqual(send, {
        gated: true,
        reason: RISK_REASONS.riskyText,
        target: "Enviar",
        category: "money",
    });

    const confirm = classifyCommand(
        { type: "long_press", args: { text: "Confirmar" } },
        { foregroundPackage: MONEY_APP },
    );
    assert.equal(confirm.gated, true);
    assert.equal(confirm.reason, RISK_REASONS.riskyText);
    assert.equal(confirm.target, "Confirmar");
    assert.equal(confirm.category, "money");
});

test("a neutral text tap inside a money app is gated as money", () => {
    for (const type of ["tap", "long_press"]) {
        for (const text of ["Continuar", "Aceptar", "Siguiente"]) {
            const verdict = classifyCommand(
                { type, args: { text } },
                { foregroundPackage: MONEY_APP },
            );
            // A label exists, so the reason stays the text one and the phone
            // can say which node it is asking about.
            assert.deepEqual(
                verdict,
                {
                    gated: true,
                    reason: RISK_REASONS.riskyText,
                    target: text,
                    category: "money",
                },
                `${type} "${text}"`,
            );
        }
    }
});

test("id and coordinate taps inside a money app are money", () => {
    const byId = classifyCommand(
        { type: "tap", args: { id: "cl.bancoestado.app:id/pay" } },
        { foregroundPackage: MONEY_APP },
    );
    assert.deepEqual(byId, {
        gated: true,
        reason: RISK_REASONS.sensitiveApp,
        target: "cl.bancoestado.app:id/pay",
        category: "money",
    });

    const byXY = classifyCommand(
        { type: "long_press", args: { x: 540, y: 1800 } },
        { foregroundPackage: MONEY_APP },
    );
    assert.deepEqual(byXY, {
        gated: true,
        reason: RISK_REASONS.sensitiveApp,
        target: "540,1800",
        category: "money",
    });
});

test("a data wipe inside a money app is money, not destructive", () => {
    const verdict = classifyCommand(
        { type: "tap", args: { text: "Borrar datos" } },
        { foregroundPackage: MONEY_APP },
    );
    assert.equal(verdict.gated, true);
    assert.equal(verdict.reason, RISK_REASONS.riskyText);
    assert.equal(verdict.target, "Borrar datos");
    assert.equal(verdict.category, "money");
});

test("type with submit inside a money app is money; composing stays free", () => {
    const submit = classifyCommand(
        { type: "type", args: { text: "10000", submit: true } },
        { foregroundPackage: MONEY_APP },
    );
    assert.deepEqual(submit, {
        gated: true,
        reason: RISK_REASONS.typeSubmit,
        category: "money",
    });

    const composing = classifyCommand(
        { type: "type", args: { text: "10000" } },
        { foregroundPackage: MONEY_APP },
    );
    assert.equal(composing.gated, false);
});

test("plain send stays a message outside money apps", () => {
    for (const foregroundPackage of [null, "com.whatsapp", "com.android.settings"]) {
        const verdict = classifyCommand(
            { type: "tap", args: { text: "Enviar" } },
            { foregroundPackage },
        );
        assert.equal(verdict.category, "message", String(foregroundPackage));
    }
    // WhatsApp is sensitive but not money: "Continuar" stays free there.
    assert.equal(
        classifyCommand(
            { type: "tap", args: { text: "Continuar" } },
            { foregroundPackage: "com.whatsapp" },
        ).gated,
        false,
    );
});

test("send-money phrases are money even without a foreground app", () => {
    const phrases = [
        "Enviar dinero",
        "Transferencia",
        "Giro",
        "Remesa",
        "Recargar",
        "Abonar",
        "Donar",
        "Send money",
        "Top up",
        "Donate",
    ];
    for (const text of phrases) {
        assert.equal(riskyTextCategory(text), "money", `"${text}" should be money`);
        assert.equal(
            classifyCommand({ type: "tap", args: { text } }).category,
            "money",
            `"${text}" tap should be money`,
        );
    }
});

test("system state and open-url are free while hardware/system toggles are device-gated", () => {
    for (const args of [
        { action: "state" },
        { action: "open-url", value: "https://maps.google.com/?q=Santiago" },
    ]) {
        const verdict = classifyCommand({ type: "system", args });
        assert.equal(verdict.gated, false, JSON.stringify(args));
        assert.equal(verdict.reason, "free");
    }
    for (const args of [
        { action: "torch", value: "on" },
        { action: "volume", stream: "media", value: "60" },
        { action: "ringer", value: "vibrate" },
        { action: "media", value: "play_pause" },
        { action: "wifi", value: "on" },
        { action: "bluetooth", value: "off" },
        { action: "brightness", value: "auto" },
        { action: "dnd", value: "priority" },
        { action: "power-saver", value: "on" },
        { action: "rotation", value: "off" },
        { action: "dark-mode", value: "on" },
        { action: "alarm", value: "07:30" },
        { action: "timer", value: "300" },
    ]) {
        const verdict = classifyCommand({ type: "system", args });
        assert.equal(verdict.gated, true, JSON.stringify(args));
        assert.equal(verdict.category, "device", JSON.stringify(args));
        assert.equal(verdict.reason, RISK_REASONS.deviceControl, JSON.stringify(args));
        assert.equal(verdict.target, args.action);
    }
});
