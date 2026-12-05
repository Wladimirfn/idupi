package com.idupi.app.data.phone.project

import com.idupi.app.domain.model.Project
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectIntentParserTest {

    @Test
    fun `asks for a project without naming one`() {
        val intent = ProjectIntentParser.parse("quiero avanzar en un proyecto")
        assertEquals(ProjectIntent.Open(query = null, target = null, agent = null), intent)
    }

    @Test
    fun `accepts the other generic phrasings`() {
        assertEquals(
            ProjectIntent.Open(query = null, target = null, agent = null),
            ProjectIntentParser.parse("Avancemos con un proyecto."),
        )
        assertEquals(
            ProjectIntent.Open(query = null, target = null, agent = null),
            ProjectIntentParser.parse("sigamos con un proyecto"),
        )
        assertEquals(
            ProjectIntent.Open(query = null, target = null, agent = null),
            ProjectIntentParser.parse("trabajar en un proyecto"),
        )
    }

    @Test
    fun `extracts the project after abre el proyecto`() {
        assertEquals(
            ProjectIntent.Open(query = "idupi server", target = null, agent = null),
            ProjectIntentParser.parse("abre el proyecto IDUPI Server"),
        )
    }

    @Test
    fun `extracts the project after sigamos con`() {
        assertEquals(
            ProjectIntent.Open(query = "idupi", target = null, agent = null, explicit = false),
            ProjectIntentParser.parse("sigamos con idupi"),
        )
    }

    @Test
    fun `folds accents when extracting the project`() {
        assertEquals(
            ProjectIntent.Open(query = "optico", target = null, agent = null),
            ProjectIntentParser.parse("trabajar en el proyecto Óptico"),
        )
    }

    @Test
    fun `reads the target`() {
        assertEquals(
            ProjectTarget.PC,
            ProjectIntentParser.parse("abre el proyecto idupi en el PC").let { (it as ProjectIntent.Open).target },
        )
        assertEquals(
            ProjectTarget.PHONE,
            ProjectIntentParser.parse("sigamos con idupi en el teléfono").let { (it as ProjectIntent.Open).target },
        )
        assertEquals(
            ProjectTarget.BOTH,
            ProjectIntentParser.parse("abre el proyecto idupi en los dos").let { (it as ProjectIntent.Open).target },
        )
        assertEquals(
            ProjectTarget.BOTH,
            ProjectIntentParser.parse("sigamos con idupi en ambos").let { (it as ProjectIntent.Open).target },
        )
    }

    @Test
    fun `reads the agent and the target together`() {
        val intent = ProjectIntentParser.parse("abre el proyecto idupi con claude en el pc") as ProjectIntent.Open
        assertEquals("idupi", intent.query)
        assertEquals("claude", intent.agent)
        assertEquals(ProjectTarget.PC, intent.target)
    }

    @Test
    fun `ignores politeness and accents`() {
        assertEquals(
            ProjectIntent.Open(query = null, target = null, agent = null),
            ProjectIntentParser.parse("por favor, quiero avanzar en un proyecto, gracias"),
        )
    }

    @Test
    fun `does not hijack other open commands`() {
        assertEquals(ProjectIntent.None, ProjectIntentParser.parse("abre whatsapp"))
        assertEquals(ProjectIntent.None, ProjectIntentParser.parse("revisa mi correo"))
    }

    @Test
    fun `matches only the project phrasings`() {
        assertTrue(ProjectIntentParser.matches("sigamos con idupi"))
        assertTrue(!ProjectIntentParser.matches("pon música"))
    }

    @Test
    fun `target on its own`() {
        assertEquals(ProjectTarget.PHONE, ProjectIntentParser.targetOf("el teléfono"))
        assertEquals(ProjectTarget.PC, ProjectIntentParser.targetOf("el PC"))
        assertEquals(ProjectTarget.BOTH, ProjectIntentParser.targetOf("los dos"))
        assertNull(ProjectIntentParser.targetOf("idupi"))
    }

    @Test
    fun `fuzzy project match`() {
        val projects = listOf(
            Project("idupi", "IDUPI", "C:/idupi", isActive = true),
            Project("idupi-server", "IDUPI Server", "C:/idupi-server", isActive = false),
            Project("optico", "Óptico", "C:/optico", isActive = false),
        )

        assertEquals(
            "optico",
            (ProjectNameMatcher.match("optico", projects) as ProjectMatch.One).project.id,
        )
        assertEquals(
            2,
            (ProjectNameMatcher.match("idup", projects) as ProjectMatch.Ambiguous).candidates.size,
        )
        assertEquals(
            "idupi-server",
            (ProjectNameMatcher.match("server", projects) as ProjectMatch.One).project.id,
        )
        assertEquals(ProjectMatch.None, ProjectNameMatcher.match("inexistente", projects))
    }

    @Test
    fun `blank query lists every project`() {
        val projects = listOf(
            Project("a", "Alfa", "C:/a", isActive = true),
            Project("b", "Beta", "C:/b", isActive = false),
        )
        assertEquals(
            2,
            (ProjectNameMatcher.match(null, projects) as ProjectMatch.Ambiguous).candidates.size,
        )
        assertEquals(
            "a",
            (ProjectNameMatcher.match(null, listOf(projects.first())) as ProjectMatch.One).project.id,
        )
    }

    @Test
    fun `generic phrasings only open a project when the name matches`() {
        val projects = listOf(
            Project("idupi", "IDUPI", "C:/idupi", isActive = true),
            Project("optico", "Óptico", "C:/optico", isActive = false),
        )
        val receta = ProjectIntentParser.parse("sigamos con la receta") as ProjectIntent.Open
        assertEquals(false, receta.explicit)
        assertEquals(false, ProjectIntentParser.shouldOpen(receta, projects))
        assertEquals(false, ProjectIntentParser.shouldOpen(receta, emptyList()))

        val informe = ProjectIntentParser.parse("trabajar en el informe de ventas") as ProjectIntent.Open
        assertEquals(false, ProjectIntentParser.shouldOpen(informe, projects))

        val idupi = ProjectIntentParser.parse("sigamos con idupi") as ProjectIntent.Open
        assertEquals(true, ProjectIntentParser.shouldOpen(idupi, projects))
        assertEquals(false, ProjectIntentParser.shouldOpen(idupi, emptyList()))
    }

    @Test
    fun `proyecto, an agent or a target make the phrasing explicit`() {
        val explicitPhrases = listOf(
            "abre el proyecto receta",
            "quiero avanzar en un proyecto",
            "trabajar en optico con claude",
            "sigamos con optico en el pc",
        )
        for (phrase in explicitPhrases) {
            val intent = ProjectIntentParser.parse(phrase) as ProjectIntent.Open
            assertTrue(phrase, ProjectIntentParser.shouldOpen(intent, emptyList()))
        }
    }
}
