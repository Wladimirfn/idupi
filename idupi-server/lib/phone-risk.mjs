// Phone command risk classifier (phone-approvals, T1).
//
// Pure on purpose: the same command plus the foreground package always answers
// the same verdict, so the store, the routes and the tests can all depend on
// it without I/O. Reading and navigating the phone stays free; the owner
// approves anything outbound or irreversible.
//
// Whole-word matching is the point: "Enviar" is risky, "Reenviar" is not, and
// "Pagaré mañana" is a plan, not a payment. Diacritics are stripped before
// matching so "enviár" behaves like "enviar".

/** Verbs that turn a tap into an outbound or irreversible action, by kind. */
export const RISKY_VERB_CATEGORIES = {
    // Outbound text to another person: a bubble request already approves these.
    message: ["enviar", "send", "compartir", "share", "publicar", "post"],
    // Money leaves the owner's account or changes a payment. Multi-word
    // send-money phrases come first so "enviar dinero" resolves to money and
    // never to the plain "enviar" message verb (money is also checked before
    // message in CATEGORY_PRECEDENCE).
    money: [
        "enviar dinero", "send money", "top up",
        "transferir", "transferencia", "transfer",
        "giro", "remesa", "recargar", "abonar", "donar", "donate",
        "pagar", "pay", "comprar", "buy",
    ],
    // Removes data or content for good. Uninstalling an app (phone-dashboard
    // T3) is irreversible too: without these words the agent could uninstall
    // an app without the owner's approval.
    destructive: ["eliminar", "borrar", "delete", "desinstalar", "desinstala", "uninstall"],
    // Confirms something the owner did not spell out; kept gated to be safe.
    confirmation: ["aprobar", "approve", "confirmar", "confirm"],
};

/** Every risky verb, flattened; kept for callers that only need the set. */
export const RISKY_VERBS = Object.values(RISKY_VERB_CATEGORIES).flat();

// Messaging, email, payment and banking apps where a blind tap or a typed
// message is one confirmation away from leaving the phone. Exact package names
// where the app id is stable, plus substring prefixes for the long tail: any
// package containing "bank", "banco", "pay" or "wallet" is treated as money.
export const MONEY_PACKAGE_NAMES = [
    "com.mercadopago.wallet",
    "com.paypal.android.p2pmobile",
];

export const MESSAGING_PACKAGE_NAMES = [
    "com.whatsapp",
    "com.whatsapp.w4b",
    "org.telegram.messenger",
    "com.facebook.orca",
    "com.facebook.messenger",
    "com.instagram.android",
    "com.google.android.gm",
    "com.microsoft.office.outlook",
    "com.samsung.android.messaging",
    "com.google.android.apps.messaging",
    "org.thoughtcrime.securesms",
];

export const SENSITIVE_PACKAGE_NAMES = [
    ...MESSAGING_PACKAGE_NAMES,
    ...MONEY_PACKAGE_NAMES,
];

// Substring tokens that make any package money. `pay` also covers Google Pay
// and wallet ids that do not use the exact names above.
export const MONEY_PACKAGE_TOKENS = ["bank", "banco", "pay", "wallet"];
export const SENSITIVE_PACKAGE_TOKENS = MONEY_PACKAGE_TOKENS;

// Chilean banks whose package id does not carry a token above.
export const MONEY_PACKAGE_PREFIXES = [
    "cl.santander",
    "com.santander",
    "cl.bci.",
    "com.bci.",
];
export const SENSITIVE_PACKAGE_PREFIXES = MONEY_PACKAGE_PREFIXES;

/** Reason codes stored in an approval and printed by the CLI. */
export const RISK_REASONS = {
    typeSubmit: "type_submit",
    riskyText: "risky_text",
    sensitiveApp: "sensitive_app",
    phoneDetected: "phone_detected_risky_target",
    // Shell commands carry their own labels (phone-shell T4/T4b) instead of
    // the generic "risky_text" a tap-based delete used to produce.
    shellOptimization: "shell_optimization",
    shellDestructive: "shell_destructive",
    shellPlan: "shell_plan",
    // lan-devices T4: pairing or controlling a device on the owner's Wi-Fi.
    deviceControl: "device_control",
};

/**
 * Extra detail stored on an approval when the destructive step has a shape the
 * phone must word differently (phone-dashboard, T6). `data_wipe` means the tap
 * clears app data or storage: it is gated like any other destructive step and
 * the bubble says what is lost before asking. The value is additive; older
 * clients ignore it.
 */
export const RISK_KINDS = {
    dataWipe: "data_wipe",
    // T4b: the batch plan contains uninstall or disable, so the phone must ask
    // it by voice instead of a silent card. Additive: older clients ignore it.
    batchDestructive: "batch_destructive",
};

// A data wipe clears the app's data or the device storage; clearing the cache
// never matches. Up to two filler words are allowed so the confirmation-sheet
// variants ("borrar todos los datos", "clear app data") are caught too. This
// only recognizes the phrase: the command is gated as any destructive step,
// never refused (owner correction, phone-dashboard T6).
const DATA_WIPE_PATTERN = new RegExp(
    "(^|[^\\p{L}\\p{N}])(borrar|eliminar|clear)(?:\\s+[\\p{L}]+){0,2}\\s+" +
    "(datos|almacenamiento|data|storage)(?=$|[^\\p{L}\\p{N}])",
    "u",
);

/** True when the text asks to clear app data or storage, in Spanish or English. */
export function isDataWipeText(value) {
    const normalized = normalizeRiskText(value);
    if (normalized.length === 0) return false;
    return DATA_WIPE_PATTERN.test(normalized);
}

// Most restrictive first: "Confirmar pago" is money, not a confirmation, and
// "Eliminar y confirmar" is destructive.
const CATEGORY_PRECEDENCE = ["destructive", "money", "confirmation", "message"];

const CATEGORY_PATTERNS = Object.fromEntries(CATEGORY_PRECEDENCE.map((category) => [
    category,
    new RegExp(
        `(^|[^\\p{L}\\p{N}])(${RISKY_VERB_CATEGORIES[category].join("|")})(?=$|[^\\p{L}\\p{N}])`,
        "u",
    ),
]));

const RISKY_TEXT_PATTERN = new RegExp(
    `(^|[^\\p{L}\\p{N}])(${RISKY_VERBS.join("|")})(?=$|[^\\p{L}\\p{N}])`,
    "u",
);

/** Lowercase and strip combining marks so accents never hide a verb. */
export function normalizeRiskText(value) {
    if (typeof value !== "string") return "";
    return value
        .normalize("NFD")
        .replace(/\p{M}/gu, "")
        .toLowerCase();
}

/**
 * Category of the risky verb in `text` ("message", "money", "destructive" or
 * "confirmation"), or null when the text is not risky. The most restrictive
 * category wins when a phrase carries more than one verb.
 */
export function riskyTextCategory(text) {
    const normalized = normalizeRiskText(text);
    if (normalized.length === 0) return null;
    for (const category of CATEGORY_PRECEDENCE) {
        if (CATEGORY_PATTERNS[category].test(normalized)) return category;
    }
    return null;
}

/** True when the text is, or contains as a whole word, a risky verb. */
export function isRiskyText(text) {
    const normalized = normalizeRiskText(text);
    if (normalized.length === 0) return false;
    return RISKY_TEXT_PATTERN.test(normalized);
}

/** True for bank, wallet and payment packages. */
export function isMoneyPackage(packageName) {
    if (typeof packageName !== "string" || packageName.length === 0) return false;
    const name = packageName.toLowerCase();
    if (MONEY_PACKAGE_NAMES.includes(name)) return true;
    if (MONEY_PACKAGE_TOKENS.some((token) => name.includes(token))) return true;
    return MONEY_PACKAGE_PREFIXES.some((prefix) => name.startsWith(prefix));
}

/** True for messaging, chat and email packages. */
export function isMessagingPackage(packageName) {
    if (typeof packageName !== "string" || packageName.length === 0) return false;
    return MESSAGING_PACKAGE_NAMES.includes(packageName.toLowerCase());
}

/** True for messaging, email, payment and banking packages. */
export function isSensitivePackage(packageName) {
    return isMessagingPackage(packageName) || isMoneyPackage(packageName);
}

function targetOf(args) {
    if (typeof args.id === "string" && args.id.length > 0) return args.id;
    if (Number.isInteger(args.x) && Number.isInteger(args.y)) return `${args.x},${args.y}`;
    return null;
}

/**
 * Classifies one already-normalized command.
 *
 * `category` is only present on gated verdicts: it tells an owner bubble turn
 * which steps its request already approves ("message") and which still wait
 * ("money", "destructive", "confirmation", "sensitive_app").
 *
 * `riskKind` is optional and only present when the phone must word the
 * destructive step differently (`data_wipe`, phone-dashboard T6).
 *
 * @param {{type?: string, args?: object}} command
 * @param {{foregroundPackage?: string | null}} [context]
 * @returns {{gated: boolean, reason: string, target?: string, category?: string, riskKind?: string}}
 */
export function classifyCommand(command, { foregroundPackage = null } = {}) {
    const type = command && typeof command === "object" ? command.type : undefined;
    const args = command && typeof command === "object" && command.args &&
        typeof command.args === "object" && !Array.isArray(command.args)
        ? command.args
        : {};

    if (type === "type") {
        if (args.submit === true) {
            // Sending composed text is a messaging step, but inside a bank or
            // wallet app that submit can move money, so money wins there
            // (phase 2, F1). An owner turn covers the message case only.
            return {
                gated: true,
                reason: RISK_REASONS.typeSubmit,
                category: isMoneyPackage(foregroundPackage) ? "money" : "message",
            };
        }
        // Composing text changes nothing until a send: the submit flag above
        // and the phone-side node check own that boundary.
        return { gated: false, reason: "free" };
    }

    if (type === "settings" || type === "open-alert" || type === "contacts" || type === "media") {
        // phone-dashboard T7 / alert-actions T1 / agent-direct-actions T4:
        // a fixed settings screen, opening an alert, looking up a contact and
        // listing/pulling images (presentations F1) are read-only. Nothing is
        // sent or changed by them.
        return { gated: false, reason: "free" };
    }

    if (type === "reply" || type === "message") {
        // alert-actions T1 / agent-direct-actions T4: sending a message to a
        // conversation or to a resolved contact is outbound text, the same
        // category as `type --submit`. An owner turn is its consent; outside
        // one it waits for the owner.
        return { gated: true, reason: RISK_REASONS.typeSubmit, category: "message" };
    }

    if (type === "tap" || type === "long_press") {
        // Money first (phase 2, F1): inside a bank or wallet app ANY tap or
        // long press can move the owner's money, including a neutral label
        // ("Continuar", "Aceptar") or a coordinate press. Its own category
        // never softens it to message/confirmation/destructive; the label, when
        // there is one, only shapes the reason and the target.
        if (isMoneyPackage(foregroundPackage)) {
            const label = typeof args.text === "string" ? args.text : null;
            const target = label ?? targetOf(args);
            return {
                gated: true,
                reason: label !== null ? RISK_REASONS.riskyText : RISK_REASONS.sensitiveApp,
                target,
                category: "money",
            };
        }
        if (typeof args.text === "string") {
            // A data wipe is destructive like any other delete, but the owner
            // asked for a reasoned question, not a hard block: the approval
            // carries the kind so the phone can say what is lost (T6).
            if (isDataWipeText(args.text)) {
                return {
                    gated: true,
                    reason: RISK_REASONS.riskyText,
                    target: args.text,
                    category: "destructive",
                    riskKind: RISK_KINDS.dataWipe,
                };
            }
            const category = riskyTextCategory(args.text);
            if (category !== null) {
                return {
                    gated: true,
                    reason: RISK_REASONS.riskyText,
                    target: args.text,
                    category,
                };
            }
        }
        const target = targetOf(args);
        if (target !== null && isSensitivePackage(foregroundPackage)) {
            return {
                gated: true,
                reason: RISK_REASONS.sensitiveApp,
                target,
                category: "message",
            };
        }
        return { gated: false, reason: "free" };
    }

    if (type === "system") {
        // Direct phone system controls: reading state and opening safe web/maps
        // URLs are free (like `status`/`open`). Hardware/system toggles are
        // category `device` (auto-approved inside an owner bubble turn, gated
        // outside one).
        const action = typeof args.action === "string" ? args.action : "";
        if (action === "state" || action === "open-url") {
            return { gated: false, reason: "free" };
        }
        if (action.length > 0) {
            return {
                gated: true,
                reason: RISK_REASONS.deviceControl,
                target: action,
                category: "device",
            };
        }
        return { gated: false, reason: "free" };
    }

    if (type === "devices") {
        // lan-devices T4 + home-control T3/T9: listing and scanning the Wi-Fi
        // is a read, `set` only labels a device, and `care options|info|updates`
        // plus `explain` only read/rank care. All of those are free. Pairing,
        // sending the TV PIN, any remote action, `care optimize`, an
        // `apply`/`revert` and the network-adb actions change another physical
        // device, so they are the `device` category: auto-approved inside an
        // owner turn (not money) and waiting for the owner outside one.
        const action = typeof args.action === "string" ? args.action : "";
        const target = typeof args.id === "string" ? args.id : null;
        if (action === "care") {
            if (args.op === "optimize") {
                return {
                    gated: true,
                    reason: RISK_REASONS.deviceControl,
                    target,
                    category: "device",
                };
            }
            return { gated: false, reason: "free" };
        }
        if (action === "explain") {
            return { gated: false, reason: "free" };
        }
        if (action === "get") {
            // Xiaomi sensors (T5): reading sensor values changes nothing.
            return { gated: false, reason: "free" };
        }
        if (action === "do") {
            // `devices do volume_get` only reads the current level.
            const doAction = args.do && typeof args.do === "object" ? args.do.action : null;
            if (doAction === "volume_get") return { gated: false, reason: "free" };
            return {
                gated: true,
                reason: RISK_REASONS.deviceControl,
                target,
                category: "device",
            };
        }
        if (action === "pair" || action === "pin" ||
            action === "apply" || action === "revert" ||
            action === "adb-pair" || action === "adb-connect"
        ) {
            return {
                gated: true,
                reason: RISK_REASONS.deviceControl,
                target,
                category: "device",
            };
        }
        if (action === "adb-shell") {
            // desk-hardening M3: adb-shell runs an arbitrary command ON the
            // TV as the TV's (often privileged) shell. An owner turn is not
            // enough consent for that, so it always waits for an explicit
            // approval, even inside a bubble or desk turn.
            return {
                gated: true,
                reason: RISK_REASONS.deviceControl,
                target,
                category: "device",
                neverAutoApprove: true,
            };
        }
        return { gated: false, reason: "free" };
    }

    if (type === "guardian") {
        // Guardian keeps a watch list and re-applies levels. `list` reads it
        // (free). `add`, `remove` and `run` change how apps run (background
        // limit, standby bucket, stop at screen off) but are reversible, so
        // they are an optimization step like trim-caches/background: auto in
        // an owner turn, parked outside one.
        const action = typeof args.action === "string" ? args.action : "";
        if (action === "add" || action === "remove" || action === "run") {
            return {
                gated: true,
                reason: RISK_REASONS.shellOptimization,
                target: typeof args.package === "string" ? args.package : null,
                category: "optimization",
            };
        }
        return { gated: false, reason: "free" };
    }

    if (type === "shell") {
        // phone-shell T4 + T4b: the typed shell surface. Reading device state
        // (`info`, `scan`) and undoing a disable (`enable`) change nothing the
        // owner cares about; freeing space, stopping or background-limiting an
        // app is an optimization (auto in an owner turn, like `message`);
        // disabling or uninstalling a package is destructive; a batch is one
        // plan that always waits for the owner as ONE approval.
        const action = typeof args.action === "string" ? args.action : "";
        const target = typeof args.package === "string" ? args.package : null;
        if (action === "info" || action === "scan" || action === "enable") {
            return { gated: false, reason: "free" };
        }
        if (action === "disable" || action === "uninstall") {
            return {
                gated: true,
                reason: RISK_REASONS.shellDestructive,
                target,
                category: "destructive",
            };
        }
        if (
            action === "trim-caches" || action === "force-stop" ||
            action === "background" || action === "free-ram" || action === "standby"
        ) {
            return {
                gated: true,
                reason: RISK_REASONS.shellOptimization,
                target,
                category: "optimization",
            };
        }
        if (action === "batch") {
            const steps = Array.isArray(args.steps) ? args.steps : [];
            const destructive = steps.some(
                (step) => step && (step.action === "uninstall" || step.action === "disable"),
            );
            return {
                gated: true,
                reason: RISK_REASONS.shellPlan,
                target: null,
                // `plan` is not money, so an owner turn auto-approves the whole
                // batch as one grant (phone-store.test.mjs); outside a turn it
                // waits as a single plan approval.
                category: "plan",
                ...(destructive ? { riskKind: RISK_KINDS.batchDestructive } : {}),
            };
        }
        // An action the store would reject anyway: keep it free here so the
        // classifier never invents a gate for a command that cannot run.
        return { gated: false, reason: "free" };
    }

    return { gated: false, reason: "free" };
}
