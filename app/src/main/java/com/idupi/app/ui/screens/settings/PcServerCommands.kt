package com.idupi.app.ui.screens.settings

/** One copyable command shown in Ajustes → "Servidor del PC". */
internal data class PcServerCommand(
    val title: String,
    val command: String,
    val description: String,
)

/**
 * The exact commands the owner copies from "Servidor del PC" (A1), kept apart
 * from Compose so the strings are JVM-tested. The copy button pastes them
 * verbatim: they run from the IDUPI folder at the repository root, which is
 * what `start-server.ps1` expects (`-Port` and `-Restart` are its real
 * parameters).
 */
internal object PcServerCommands {

    /** Shown above the commands, explaining the folder they run from. */
    val folderHint: String =
        "Ejecuta estos comandos en PowerShell dentro de la carpeta IDUPI: " +
            "cd \$HOME\\AndroidStudioProjects\\IDUPI"

    val restart: PcServerCommand = PcServerCommand(
        title = "Reiniciar el servidor",
        command = ".\\idupi-server\\scripts\\start-server.ps1 -Restart",
        description = "Detiene el servidor actual y lo vuelve a iniciar. Úsalo después de cambiar el código del servidor.",
    )

    val start: PcServerCommand = PcServerCommand(
        title = "Iniciar si no está corriendo",
        command = ".\\idupi-server\\scripts\\start-server.ps1",
        description = "Lo inicia en el puerto 8788. Si ya está corriendo, no hace nada.",
    )

    /** When to restart and where the failures show up. */
    val notes: List<String> = listOf(
        "Ejecuta en PowerShell dentro de la carpeta IDUPI (cd \$HOME\\AndroidStudioProjects\\IDUPI).",
        "Reiniciar cierra las terminales que tengas abiertas dentro de IDUPI.",
        "Si algo falla, revisa los registros en idupi-server\\logs\\.",
    )

    val commands: List<PcServerCommand> = listOf(restart, start)
}
