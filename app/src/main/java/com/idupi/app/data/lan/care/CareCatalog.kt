package com.idupi.app.data.lan.care

import com.idupi.app.data.edition.EditionFeatures

/**
 * The ranked care catalog (home-control T6/T7). Every entry says what it does,
 * why it may help, why it may not, its risk, how to revert it and who has to
 * do it. Unofficial/community paths are included on purpose: the owner decides.
 *
 * `options` prints `key<TAB>goal<TAB>risk<TAB>reversible<TAB>needs<TAB>title`;
 * `explain` prints the full Spanish paragraph built by [explain].
 */
object CareCatalog {

    private const val OFF = "off"

    val LG: List<CareOption> = listOf(
        CareOption(
            key = "lg.promotion.ssap",
            platform = CarePlatform.LG,
            goal = "ads",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.NONE,
            title = "Quitar promociones y anuncios del sistema",
            what = "Apaga las promociones de inicio, el salvapantallas con anuncios y la " +
                "cookie publicitaria (homePromotion, screenSaverAd, adCookie).",
            whyYes = "Es lo primero que suele quitar los anuncios del sistema, y los valores " +
                "originales quedan guardados para volver atrás.",
            whyNo = "Algunas versiones reponen las promociones tras un reinicio o una " +
                "actualización, y no todos los modelos exponen las tres claves.",
            revert = "Vuelve a escribir el valor exacto que tenía cada ajuste.",
            steps = "No toques la TV: IDUPI lee y escribe por SSAP y comprueba el resultado.",
            method = CareMethod.SSAP,
            settingsCategory = "general",
            settings = mapOf("homePromotion" to OFF, "screenSaverAd" to OFF, "adCookie" to OFF),
        ),
        CareOption(
            key = "lg.promotion.luna",
            platform = CarePlatform.LG,
            goal = "ads",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.NONE,
            title = "Quitar promociones por el canal Luna",
            what = "Envía los mismos ajustes de promociones por el aviso de Luna que usan " +
                "las herramientas de la comunidad.",
            whyYes = "A veces funciona cuando la escritura SSAP directa es rechazada por el " +
                "firmware.",
            whyNo = "El cierre del aviso no devuelve el resultado de Luna: IDUPI tiene que " +
                "releer y verificar. Algunos firmwares limitan el permiso de avisos.",
            revert = "Vuelve a escribir el valor registrado por el mismo canal Luna.",
            steps = "No toques la TV; si el aviso no aparece, prueba la opción SSAP.",
            method = CareMethod.LUNA,
            settingsCategory = "general",
            settings = mapOf("homePromotion" to OFF, "screenSaverAd" to OFF, "adCookie" to OFF),
        ),
        CareOption(
            key = "lg.liveplus.ssap",
            platform = CarePlatform.LG,
            goal = "liveplus",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.NONE,
            title = "Apagar Live Plus (ACR) por SSAP",
            what = "Apaga Live Plus, el reconocimiento automático de contenido que también " +
                "alimenta recomendaciones y publicidad.",
            whyYes = "Live Plus es una de las fuentes de ACR más conocidas; el valor previo " +
                "queda guardado.",
            whyNo = "Algunas regiones lo llaman distinto o lo fuerzan al aceptar los " +
                "acuerdos de usuario; puede volver tras una actualización.",
            revert = "Escribe de nuevo el valor original de livePlus.",
            steps = "No toques la TV; IDUPI escribe por SSAP y relee para verificar.",
            method = CareMethod.SSAP,
            settingsCategory = "option",
            settings = mapOf("livePlus" to OFF),
        ),
        CareOption(
            key = "lg.liveplus.luna",
            platform = CarePlatform.LG,
            goal = "liveplus",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.NONE,
            title = "Apagar Live Plus por el canal Luna",
            what = "Apaga livePlus mediante el aviso de Luna cuando SSAP directo no basta.",
            whyYes = "Es el camino que usan aiopylgtv y las herramientas de la comunidad " +
                "cuando el firmware bloquea la escritura directa.",
            whyNo = "Depende del permiso de avisos y de la versión de webOS; hace falta " +
                "releer para confirmar.",
            revert = "Restaura el valor original por Luna.",
            steps = "No toques la TV; si el aviso falla, usa la opción SSAP.",
            method = CareMethod.LUNA,
            settingsCategory = "option",
            settings = mapOf("livePlus" to OFF),
        ),
        CareOption(
            key = "lg.telemetry.luna",
            platform = CarePlatform.LG,
            goal = "telemetry",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.NONE,
            title = "Apagar telemetría y registro de visualización",
            what = "Apaga la colección de la lista de vistos y los registros de depuración " +
                "(watchedListCollection, dbgLogUpload, faultLogUpload).",
            whyYes = "Reduce la telemetría que la TV puede enviar sin tocar el launcher ni " +
                "el sistema.",
            whyNo = "El consentimiento puede reconstruirse desde los acuerdos de usuario o " +
                "un reinicio, y no todas las claves existen en todos los modelos.",
            revert = "Restaura los valores originales de las claves que se escribieron.",
            steps = "No toques la TV; IDUPI usa el mismo canal Luna restringido a " +
                "com.webos.settingsservice.",
            method = CareMethod.LUNA,
            settingsCategory = "option",
            settings = mapOf(
                "watchedListCollection" to OFF,
                "dbgLogUpload" to OFF,
                "faultLogUpload" to OFF,
            ),
        ),
        CareOption(
            key = "lg.liveplus.guided",
            platform = CarePlatform.LG,
            goal = "liveplus",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Apagar Live Plus a mano (recomendado)",
            what = "Recorre los ajustes de la TV para apagar Live Plus sin depender de " +
                "permisos de SSAP.",
            whyYes = "Es el camino oficial, el más estable y el que no puede romper nada.",
            whyNo = "Los nombres dependen de la versión de webOS y hay que usar el control " +
                "de la TV.",
            revert = "Vuelve a encender Live Plus en el mismo menú.",
            steps = "Ajustes > Todas las opciones > General > Live Plus: apágalo. Revisa " +
                "también Acerca de esta TV > Acuerdos de usuario.",
            method = CareMethod.GUIDED,
        ),
        CareOption(
            key = "lg.updates.info",
            platform = CarePlatform.LG,
            goal = "updates",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.NONE,
            title = "Ver versión y actualizaciones",
            what = "Lee el modelo y la versión de software de la TV y muestra dónde buscar " +
                "actualizaciones.",
            whyYes = "Saber qué firmware tienes es el primer paso antes de tocar cualquier " +
                "ajuste.",
            whyNo = "Leer no instala nada; si tu modelo no expone la información, te guía al " +
                "menú de la TV.",
            revert = "No hay nada que deshacer: solo lectura.",
            steps = "Ajustes > General > Acerca de esta TV > Buscar actualizaciones.",
            method = CareMethod.READ_ONLY,
        ),
        CareOption(
            key = "lg.home.cleanyourtv",
            platform = CarePlatform.LG,
            goal = "launcher",
            risk = CareRisk.HIGH,
            reversible = true,
            need = CareNeed.DEV_MODE,
            title = "Probar un Home alternativo (clean-your-tv)",
            what = "Instala un launcher sin anuncios con la edición sin root de " +
                "clean-your-tv.",
            whyYes = "Quita las promociones del Home de forma más completa que los ajustes " +
                "SSAP.",
            whyNo = "Riesgo alto: cambia el launcher, necesita Developer Mode y Key Server en " +
                "la TV, y puede dejar de funcionar tras una actualización.",
            revert = "Ejecuta la restauración del proyecto (cytv restore / cy tv uninstall) " +
                "o reinstala el Home original.",
            steps = "Activa Developer Mode en la TV, sigue el instalador sin root del " +
                "proyecto y conserva el comando de restauración.",
            method = CareMethod.GUIDED,
        ),
    )

    val GOOGLE_TV: List<CareOption> = listOf(
        CareOption(
            key = "gtv.appsonly.guided",
            platform = CarePlatform.GOOGLE_TV,
            goal = "ads",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Activar el modo Solo apps",
            what = "Oculta la fila de recomendaciones y anuncios del launcher de Google TV.",
            whyYes = "Es oficial, reversible y no toca paquetes ni el arranque.",
            whyNo = "El contenido patrocinado puede seguir apareciendo y pierdes el buscador " +
                "y el Asistente en la pantalla de inicio.",
            revert = "Desactiva Solo apps en Ajustes > Cuentas e inicio de sesión.",
            steps = "Ajustes > Cuentas e inicio de sesión > Solo apps.",
            method = CareMethod.GUIDED,
        ),
        CareOption(
            key = "gtv.telemetry.adb",
            platform = CarePlatform.GOOGLE_TV,
            goal = "telemetry",
            risk = CareRisk.MEDIUM,
            reversible = true,
            need = CareNeed.ADB_PAIRING,
            title = "Desactivar telemetría conocida por adb",
            what = "Desactiva solo los paquetes candidatos de diagnóstico presentes: " +
                "feedback y remotecontrol.logging.",
            whyYes = "Son candidatos concretos y el estado original de cada paquete queda " +
                "guardado para revertir.",
            whyNo = "Son diagnósticos, no fuentes de anuncios probadas; desactivarlos puede " +
                "afectar reportes o soporte. IDUPI nunca toca launcherx, gms ni setupwraith.",
            revert = "Vuelve a habilitar solo los paquetes que estaban activos antes.",
            steps = "Activa adb en la TV con el puerto de vinculación y el código; IDUPI " +
                "hace el resto y te muestra el estado.",
            method = CareMethod.ADB,
            packages = listOf(
                "com.google.android.feedback",
                "com.google.android.tv.remotecontrol.logging",
            ),
        ),
        CareOption(
            key = "gtv.optimize.adb",
            platform = CarePlatform.GOOGLE_TV,
            goal = "optimize",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.ADB_PAIRING,
            title = "Limpiar caché y medir /data",
            what = "Ejecuta pm trim-caches 999G y muestra el espacio de /data antes y " +
                "después.",
            whyYes = "Libera caché sin cerrar apps ni tocar datos, y deja la medida visible.",
            whyNo = "No detiene apps en segundo plano; para eso hay que pedirlo aparte y " +
                "elegir cuáles.",
            revert = "La caché se regenera sola; no hay nada que deshacer.",
            steps = "Activa adb en la TV; IDUPI ejecuta el recorte y te muestra los números.",
            method = CareMethod.ADB,
        ),
        CareOption(
            key = "gtv.updates.adb",
            platform = CarePlatform.GOOGLE_TV,
            goal = "updates",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.ADB_PAIRING,
            title = "Ver compilación, parche y abrir actualizaciones",
            what = "Lee modelo, compilación y parche de seguridad por adb y abre la pantalla " +
                "de actualizaciones del sistema.",
            whyYes = "No instala nada por su cuenta: te muestra lo instalado y te deja la " +
                "pantalla lista.",
            whyNo = "No consulta si hay una actualización disponible; eso lo decide la TV.",
            revert = "No hay nada que deshacer: solo lectura y abrir un menú.",
            steps = "Activa adb en la TV; IDUPI lee las propiedades y abre Ajustes del " +
                "sistema.",
            method = CareMethod.ADB,
        ),
        CareOption(
            key = "gtv.launcher.tvdetox",
            platform = CarePlatform.GOOGLE_TV,
            goal = "launcher",
            risk = CareRisk.HIGH,
            reversible = true,
            need = CareNeed.ADB_PAIRING,
            title = "Probar un launcher sin anuncios (tv-detox)",
            what = "Instala un launcher alternativo y desactiva el Home de fábrica por adb.",
            whyYes = "Es la vía de la comunidad para quitar el launcher con anuncios por " +
                "completo.",
            whyNo = "Riesgo alto: desactivar launcherx puede provocar bucles de arranque en " +
                "Chromecast y setupwraith afecta Cast y Wi-Fi. Necesitas saber recuperarlo.",
            revert = "Ejecuta el undo.sh del proyecto o vuelve a habilitar el launcher " +
                "original por adb.",
            steps = "Activa adb, instala el launcher del proyecto, desactiva el Home original " +
                "solo si aceptas el riesgo y guarda el comando de vuelta.",
            method = CareMethod.GUIDED,
        ),
    )

    val SAMSUNG: List<CareOption> = listOf(
        CareOption(
            key = "samsung.privacy.guided",
            platform = CarePlatform.SAMSUNG,
            goal = "privacy",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Revisar privacidad y anuncios en Ajustes",
            what = "Recorre los menús de privacidad, términos y publicidad de la TV Samsung.",
            whyYes = "No hay un canal local seguro para estos ajustes; el menú oficial es lo " +
                "que no rompe nada.",
            whyNo = "Los nombres cambian por modelo y región, y hay que usar el control.",
            revert = "Vuelve a aceptar o activar lo que quieras en el mismo menú.",
            steps = "Ajustes > Asistencia técnica > Términos y privacidad, y Ajustes > " +
                "General > Anuncios/Privacidad.",
            method = CareMethod.GUIDED,
        ),
        CareOption(
            key = "samsung.updates.guided",
            platform = CarePlatform.SAMSUNG,
            goal = "updates",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Buscar actualizaciones en la TV",
            what = "Abre el menú de actualización de software de la Samsung.",
            whyYes = "Es el método oficial y muestra si hay una actualización disponible.",
            whyNo = "Requiere el control de la TV; IDUPI no instala firmware.",
            revert = "No hay nada que deshacer.",
            steps = "Ajustes > Asistencia técnica > Actualización de software > Actualizar " +
                "ahora.",
            method = CareMethod.GUIDED,
        ),
    )

    val ROKU: List<CareOption> = listOf(
        CareOption(
            key = "roku.privacy.guided",
            platform = CarePlatform.ROKU,
            goal = "privacy",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Revisar privacidad y anuncios en el Roku",
            what = "Recorre los ajustes de privacidad, publicidad personalizada y ACR.",
            whyYes = "El Roku expone estos ajustes de forma oficial y reversibles.",
            whyNo = "Hay que usar el control del Roku; los nombres varían por versión.",
            revert = "Vuelve a activar lo que quieras en el mismo menú.",
            steps = "Ajustes > Privacidad > Publicidad personalizada / ACR, y Ajustes > " +
                "Privacidad > Información de uso.",
            method = CareMethod.GUIDED,
        ),
        CareOption(
            key = "roku.updates.guided",
            platform = CarePlatform.ROKU,
            goal = "updates",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.TV_STEPS,
            title = "Buscar actualizaciones en el Roku",
            what = "Abre el menú de actualización de software del Roku.",
            whyYes = "Es el camino oficial y no cambia ajustes por su cuenta.",
            whyNo = "Requiere el control; IDUPI no instala firmware.",
            revert = "No hay nada que deshacer.",
            steps = "Ajustes > Sistema > Actualización del sistema > Buscar actualizaciones.",
            method = CareMethod.GUIDED,
        ),
        CareOption(
            key = "roku.device-info",
            platform = CarePlatform.ROKU,
            goal = "info",
            risk = CareRisk.LOW,
            reversible = true,
            need = CareNeed.NONE,
            title = "Leer modelo y firmware (ECP)",
            what = "Consulta /query/device-info del Roku para mostrar modelo, versión y " +
                "número de serie.",
            whyYes = "Es una lectura sin efectos y sirve para decidir si conviene actualizar.",
            whyNo = "No dice si hay una actualización disponible, solo lo instalado.",
            revert = "No hay nada que deshacer: solo lectura.",
            steps = "No toques la TV; IDUPI consulta el Roku por la red.",
            method = CareMethod.READ_ONLY,
        ),
    )

    fun platformFor(driverId: String?): CarePlatform? = when (driverId) {
        "lg-webos" -> CarePlatform.LG
        "android-tv" -> CarePlatform.GOOGLE_TV
        "samsung-tizen" -> CarePlatform.SAMSUNG
        "roku" -> CarePlatform.ROKU
        else -> null
    }

    fun forPlatform(platform: CarePlatform?): List<CareOption> = when (platform) {
        CarePlatform.LG -> LG
        CarePlatform.GOOGLE_TV -> GOOGLE_TV
        CarePlatform.SAMSUNG -> SAMSUNG
        CarePlatform.ROKU -> ROKU
        null -> emptyList()
    }

    /** The menu this edition may offer; without [networkAdb], nothing that needs adb. */
    fun forDevice(
        driverId: String?,
        networkAdb: Boolean = EditionFeatures.networkAdb,
    ): List<CareOption> = offered(platformFor(driverId), networkAdb)

    fun find(
        platform: CarePlatform?,
        key: String,
        networkAdb: Boolean = EditionFeatures.networkAdb,
    ): CareOption? = offered(platform, networkAdb).firstOrNull { it.key == key }

    private fun offered(platform: CarePlatform?, networkAdb: Boolean): List<CareOption> =
        forPlatform(platform).filter {
            networkAdb || (it.need != CareNeed.ADB_PAIRING && it.method != CareMethod.ADB)
        }

    /** `key<TAB>goal<TAB>risk<TAB>reversible<TAB>needs<TAB>title` */
    fun line(option: CareOption): String = listOf(
        option.key,
        option.goal,
        option.risk.wire,
        if (option.reversible) "1" else "0",
        option.need.wire,
        option.title,
    ).joinToString("\t")

    fun lines(options: List<CareOption>): String = options.joinToString("\n") { line(it) }

    fun explain(option: CareOption): String = buildString {
        append(option.title).append(".\n\n")
        append("Qué hace: ").append(option.what).append("\n")
        append("Por qué sí: ").append(option.whyYes).append("\n")
        append("Por qué no: ").append(option.whyNo).append("\n")
        append("Riesgo: ").append(option.risk.label.lowercase()).append(". ")
        append("Reversible: ").append(if (option.reversible) "sí" else "no").append(".\n")
        append("Cómo deshacerlo: ").append(option.revert).append("\n")
        append("Pasos: ").append(option.steps)
        if (option.need != CareNeed.NONE) {
            append("\nNecesita: ").append(option.need.label.lowercase()).append(".")
        }
    }
}
