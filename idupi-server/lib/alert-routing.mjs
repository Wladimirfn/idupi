// Alert-instruction routing (alert-actions, T1).
//
// An instruction written on an alert can be two very different jobs:
//   - a phone action ("envíale...", "abre la cámara y toma una foto"), which
//     belongs to the phone agent as an owner turn, and
//   - an investigation ("revisa si este error afecta el proyecto"), which
//     belongs to the read-only PC agent inside the selected project.
//
// The rule is deliberately small and pure: no project selected -> phone; a
// project selected -> investigation ONLY when the instruction carries no phone
// verb. A project does not turn a "responde a Gustavo" into a code review.
//
// Verb matching is accent-insensitive and whole-word: "envía" matches,
// "reenviar" does not, and "revisa" never routes to the phone.

/** Chrome/phone actions that mean the owner wants something done on the phone. */
export const PHONE_INSTRUCTION_VERBS = [
    // Send / answer / write.
    "envia", "envialo", "enviala", "enviale", "enviales", "enviar", "enviarles",
    "responde", "respondele", "responder", "contesta", "contestale", "contestar",
    "escribe", "escribele", "escribale", "escribir", "manda", "mandale", "mandalo",
    "mandala", "mandame", "mandar", "mandarles", "comparte", "compartele",
    // Open / navigate.
    "abre", "abreme", "abrir", "abrirle", "busca", "buscame", "buscar",
    "whatsapp", "telegram", "messenger", "instagram", "gmail", "outlook",
    // Calls, calendar and reminders.
    "llama", "llamale", "llamame", "llamar", "marca", "marcar", "marcame",
    "agenda", "agendar", "agendame", "recuerdame", "recordarme", "recordar",
    // Camera / media.
    "saca", "sacale", "sacar", "toma", "tomale", "tomar", "foto", "fotos",
    "camara", "selfie", "video", "graba", "grabar",
    // Device actions and optimization.
    "instala", "instalar", "desinstala", "desinstalar", "activa", "activar",
    "desactiva", "desactivar", "prende", "prender", "apaga", "apagar",
    "reinicia", "reiniciar", "optimiza", "optimizar", "limpia", "limpiar",
    "libera", "liberar", "sube", "subir", "baja", "bajar", "reproduce",
    "reproducir", "pausa", "pausar", "toca", "tocar", "selecciona",
    "seleccionar", "agrega", "agregar",
];

const PHONE_VERB_SET = new Set(PHONE_INSTRUCTION_VERBS);

/** Lowercase and strip combining marks so "envíale" and "enviale" match. */
export function normalizeInstructionText(value) {
    if (typeof value !== "string") return "";
    return value
        .normalize("NFD")
        .replace(/\p{M}/gu, "")
        .toLowerCase();
}

const PHONE_VERB_PATTERN = new RegExp(
    "(^|[^\\p{L}\\p{N}])(" +
    [...PHONE_VERB_SET].map((verb) => verb.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|") +
    ")(?=$|[^\\p{L}\\p{N}])",
    "u",
);

/** True when the instruction names an action that belongs on the phone. */
export function hasPhoneVerb(instruction) {
    const normalized = normalizeInstructionText(instruction);
    if (normalized.length === 0) return false;
    return PHONE_VERB_PATTERN.test(normalized);
}

/**
 * The routing rule from the contract.
 *
 * @param {string} instruction the owner's instruction on the alert
 * @param {{ id?: string, name?: string, path?: string } | null} [project] the
 *   selected project, or null when none is selected
 * @returns {"phone" | "investigation"}
 */
export function decideAlertRoute(instruction, project = null) {
    const hasProject = Boolean(
        project &&
        typeof project === "object" &&
        typeof project.path === "string" &&
        project.path.trim().length > 0,
    );
    if (!hasProject) return "phone";
    return hasPhoneVerb(instruction) ? "phone" : "investigation";
}

/**
 * Stable key the phone app uses for a conversation (`inboxConversationKey` on
 * Android: `app|conversation`). It is what `reply` and `open-alert` take.
 */
export function conversationKeyFor(item = {}) {
    const app = typeof item.app === "string" ? item.app : "";
    const conversation = typeof item.conversation === "string" ? item.conversation : "";
    return app.length > 0 || conversation.length > 0 ? `${app}|${conversation}` : "";
}

/** How many previous messages of the same conversation travel as context. */
export const ALERT_CONTEXT_RELATED_LIMIT = 5;

/**
 * The alert as the phone prompt sees it. Everything here is third-party DATA;
 * the prompt wraps it in `<alert_context>` and says so. The conversation key is
 * included because the agent must pass it verbatim to `reply` / `open-alert`.
 *
 * @param {object} item inbox item
 * @param {object[]} [related] earlier items of the same app + conversation
 * @param {Array<object | string>} [styleSamples] owner's own lines for this
 *   contact (notify-flow T10)
 * @returns {object | null}
 */
export function buildAlertContext(item, related = [], styleSamples = []) {
    if (!item || typeof item !== "object") return null;
    const previous = Array.isArray(related) ? related : [];
    return {
        alertId: typeof item.id === "string" ? item.id : "",
        app: typeof item.app === "string" ? item.app : "",
        appLabel: typeof item.appLabel === "string" ? item.appLabel : "",
        sender: typeof item.sender === "string" ? item.sender : "",
        conversation: typeof item.conversation === "string" ? item.conversation : "",
        conversationKey: conversationKeyFor(item),
        notificationKey: typeof item.notificationKey === "string" ? item.notificationKey : "",
        text: typeof item.text === "string" ? item.text : "",
        summary: typeof item.summary === "string" ? item.summary : "",
        suggestedReply: typeof item.suggestedReply === "string" ? item.suggestedReply : "",
        related: previous
            .slice(0, ALERT_CONTEXT_RELATED_LIMIT)
            .map((entry) => ({
                sender: typeof entry?.sender === "string" ? entry.sender : "",
                text: typeof entry?.text === "string" ? entry.text : "",
                postedAt: typeof entry?.postedAt === "string" ? entry.postedAt : "",
            }))
            .filter((entry) => entry.text.length > 0),
        // notify-flow T10: the owner's own lines for this contact, text only.
        styleSamples: (Array.isArray(styleSamples) ? styleSamples : [])
            .map((entry) => (typeof entry === "string" ? entry : entry?.text))
            .filter((entry) => typeof entry === "string" && entry.trim().length > 0)
            .slice(0, 12),
    };
}
