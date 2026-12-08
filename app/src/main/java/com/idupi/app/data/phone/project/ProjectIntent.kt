package com.idupi.app.data.phone.project

import com.idupi.app.domain.model.Project
import java.text.Normalizer
import java.util.Locale

/** Where the owner wants the project's terminal (G2). */
enum class ProjectTarget { PHONE, PC, BOTH }

/**
 * One recognized "work on a project" utterance (G2).
 *
 * [query] is the project fragment exactly as spoken (still un-folded), or null
 * when the owner asked for a project without naming one. [target] and [agent]
 * are optional refinements the owner may say in the same sentence.
 * [explicit] is true when the sentence clearly asks for a project (it says
 * "proyecto", names an agent or a target); a bare "sigamos con X" is not
 * explicit and only opens a project when X matches a known project.
 */
sealed interface ProjectIntent {

    data class Open(
        val query: String? = null,
        val target: ProjectTarget? = null,
        val agent: String? = null,
        val explicit: Boolean = true,
    ) : ProjectIntent

    data object None : ProjectIntent
}

/**
 * Deterministic parser for the bubble's "quiero avanzar en un proyecto" intent
 * (G2). Pure Kotlin so every phrasing is pinned by a JVM test.
 *
 * It recognizes "quiero avanzar en un proyecto", "avancemos con un proyecto",
 * "abre el proyecto X", "sigamos con X", "trabajar en X" (with or without the
 * word "proyecto"), plus an optional target ("en el PC" / "en el teléfono" /
 * "en los dos") and an optional agent ("con claude").
 */
object ProjectIntentParser {

    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^a-z0-9 ]+")
    private val MULTISPACE = Regex("\\s+")

    /** Politeness and filler that never changes the intent. */
    private val POLITE_PREFIX = Regex(
        """^(?:(?:oye|hey|hola|por favor|disculpa|me puedes|puedes|podrias|quiero que|necesito que|te pido que)[,\s]+)+""",
    )
    private val POLITE_SUFFIX = Regex("""\s+(?:por favor|gracias)$""")

    private val BOTH_TARGET = Regex("""\ben\s+(?:los|las)\s+dos\b|\ben\s+ambos\b|\ben\s+ambas\b""")
    private val PC_TARGET = Regex(
        """\ben\s+(?:el|la)\s+(?:pc|ordenador|computadora|computador|compu)\b""",
    )
    private val PHONE_TARGET = Regex(
        """\ben\s+(?:el|la)\s+(?:telefono|celular|movil|fono)\b""",
    )

    private val AGENT = Regex(
        """\bcon\s+(claude|opencode|codex|gemini|qwen|kimi|cmdc|mcode|pi)\b""",
    )

    private val KNOWN_AGENTS = setOf(
        "claude", "opencode", "codex", "gemini", "qwen", "kimi", "cmdc", "mcode", "pi",
    )

    /**
     * Trigger phrases. The ones that already carry the word "proyecto" come
     * first so "avancemos con un proyecto" never leaves "un proyecto" as the
     * project name. Each optional group is the spoken project fragment.
     */
    private val TRIGGERS = listOf(
        Regex("""^(?:quiero\s+)?avanzar\s+(?:en|con)\s+(?:el\s+|la\s+|un\s+|una\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^avancemos\s+(?:en|con)\s+(?:el\s+|la\s+|un\s+|una\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^sigamos\s+con\s+(?:el\s+|la\s+|un\s+|una\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^(?:seguir|continuar|continua)\s+con\s+(?:el\s+|la\s+|un\s+|una\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^(?:trabajar|trabajemos|trabaja)\s+en\s+(?:el\s+|la\s+|un\s+|una\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^abre\s+(?:el\s+|la\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^abrir\s+(?:el\s+|la\s+)?proyecto(?:\s+(.+))?$"""),
        Regex("""^(?:sigamos|seguimos|continuemos|continuar|continua|avancemos)\s+con\s+(.+)$"""),
        Regex("""^(?:trabajar|trabajemos|trabaja)\s+en\s+(.+)$"""),
        Regex("""^(?:quiero\s+)?avanzar\s+(?:en|con)\s+(.+)$"""),
    )

    /** The first triggers carry the word "proyecto"; the rest are generic. */
    private const val EXPLICIT_TRIGGER_COUNT = 7

    /**
     * Whether the bubble should open the project flow for [intent]. A generic
     * phrasing ("sigamos con la receta", "trabajar en el informe") goes to the
     * agent unless its fragment matches one of [knownProjects].
     */
    fun shouldOpen(intent: ProjectIntent.Open, knownProjects: List<Project>): Boolean {
        if (intent.explicit) return true
        val query = intent.query ?: return false
        return ProjectNameMatcher.match(query, knownProjects) !is ProjectMatch.None
    }

    /** True when [text] is one of the project-opening phrasings at all. */
    fun matches(raw: String): Boolean = parse(raw) is ProjectIntent.Open

    fun parse(raw: String): ProjectIntent {
        val folded = fold(raw)
        if (folded.isEmpty()) return ProjectIntent.None

        val target = targetOf(folded)
        val agent = AGENT.find(folded)?.groupValues?.get(1)
        var cleaned = folded
        if (target != null) {
            cleaned = BOTH_TARGET.replace(cleaned, " ")
            cleaned = PC_TARGET.replace(cleaned, " ")
            cleaned = PHONE_TARGET.replace(cleaned, " ")
        }
        if (agent != null) cleaned = AGENT.replace(cleaned, " ")
        cleaned = normalizeSpaces(cleaned)
        if (cleaned.isEmpty()) return ProjectIntent.None

        val index = TRIGGERS.indexOfFirst { regex -> regex.matchEntire(cleaned) != null }
        if (index < 0) return ProjectIntent.None
        val trigger = TRIGGERS[index].matchEntire(cleaned) ?: return ProjectIntent.None
        val project = trigger.groupValues.getOrNull(1).orEmpty().trim()
        val query = project.takeIf { it.isNotEmpty() && it !in GENERIC_WORDS }
        val explicit = index < EXPLICIT_TRIGGER_COUNT || target != null || agent != null

        return ProjectIntent.Open(query = query, target = target, agent = agent, explicit = explicit)
    }

    /**
     * Target said on its own ("en el PC", "el teléfono", "los dos", "ambos
     * lados") or inside a longer answer. Null when no target is present.
     */
    fun targetOf(raw: String): ProjectTarget? {
        val folded = fold(raw)
        if (folded.isEmpty()) return null
        if (BOTH_TARGET.containsMatchIn(folded) || BARE_BOTH.containsMatchIn(folded)) {
            return ProjectTarget.BOTH
        }
        if (PC_TARGET.containsMatchIn(folded) ||
            BARE_PC.containsMatchIn(folded)
        ) {
            return ProjectTarget.PC
        }
        if (PHONE_TARGET.containsMatchIn(folded) ||
            BARE_PHONE.containsMatchIn(folded)
        ) {
            return ProjectTarget.PHONE
        }
        return null
    }

    /** True when [raw] is a known agent name ("claude", "opencode", ...). */
    fun agentOf(raw: String): String? {
        val folded = fold(raw)
        return AGENT.find(folded)?.groupValues?.get(1)
            ?: folded.split(' ').firstOrNull { it in KNOWN_AGENTS }
    }

    private val BARE_BOTH = Regex("""^(?:los|las)\s+dos$|^ambos$|^ambas$""")
    private val BARE_PC = Regex("""^(?:el|la)?\s*(?:pc|ordenador|computadora|computador|compu)$""")
    private val BARE_PHONE = Regex("""^(?:el|la)?\s*(?:telefono|celular|movil|fono)$""")

    private val GENERIC_WORDS = setOf("un", "una", "el", "la", "los", "las", "otro", "otra")

    private fun normalizeSpaces(text: String): String =
        MULTISPACE.replace(text, " ").trim()

    /** Case/accent/punctuation-insensitive form used by every match. */
    fun fold(raw: String): String {
        val lowered = raw.lowercase(Locale.ROOT)
        return Normalizer.normalize(lowered, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(MULTISPACE, " ")
            .trim()
            .replace(POLITE_PREFIX, "")
            .replace(POLITE_SUFFIX, "")
            .trim()
    }
}

/** Result of matching a spoken project fragment against the PC's projects. */
sealed interface ProjectMatch {

    data class One(val project: Project) : ProjectMatch

    /** More than one project fits; the bubble asks which one. */
    data class Ambiguous(val candidates: List<Project>) : ProjectMatch

    data object None : ProjectMatch
}

/**
 * Fuzzy project-name matcher (G2): accent/case-insensitive, exact first, then
 * prefix, then token prefix, so "idupi server" finds "IDUPI Server" and "idupi"
 * stays ambiguous when several projects share the prefix.
 */
object ProjectNameMatcher {

    fun match(rawQuery: String?, projects: List<Project>): ProjectMatch {
        if (projects.isEmpty()) return ProjectMatch.None
        val query = ProjectIntentParser.fold(rawQuery.orEmpty())
        if (query.isEmpty()) {
            return if (projects.size == 1) ProjectMatch.One(projects.first()) else ProjectMatch.Ambiguous(projects)
        }

        val exact = projects.filter {
            ProjectIntentParser.fold(it.name) == query || ProjectIntentParser.fold(it.id) == query
        }
        if (exact.size == 1) return ProjectMatch.One(exact.first())
        if (exact.size > 1) return ProjectMatch.Ambiguous(exact)

        val prefix = projects.filter { project ->
            val name = ProjectIntentParser.fold(project.name)
            val id = ProjectIntentParser.fold(project.id)
            name.startsWith(query) || query.startsWith(name) ||
                (id.isNotEmpty() && (id.startsWith(query) || query.startsWith(id)))
        }
        if (prefix.size == 1) return ProjectMatch.One(prefix.first())
        if (prefix.size > 1) return ProjectMatch.Ambiguous(prefix)

        val queryTokens = query.split(' ').filter { it.isNotEmpty() }
        val tokenMatches = projects.filter { project ->
            tokensMatch(queryTokens, ProjectIntentParser.fold(project.name).split(' ').filter { it.isNotEmpty() })
        }
        return when {
            tokenMatches.size == 1 -> ProjectMatch.One(tokenMatches.first())
            tokenMatches.size > 1 -> ProjectMatch.Ambiguous(tokenMatches)
            else -> ProjectMatch.None
        }
    }

    private fun tokensMatch(queryTokens: List<String>, projectTokens: List<String>): Boolean {
        if (queryTokens.isEmpty() || projectTokens.isEmpty()) return false
        val queryInsideProject = queryTokens.all { q ->
            projectTokens.any { token -> token.startsWith(q) }
        }
        val projectInsideQuery = projectTokens.all { token ->
            queryTokens.any { q -> q.startsWith(token) }
        }
        return queryInsideProject || projectInsideQuery
    }
}
