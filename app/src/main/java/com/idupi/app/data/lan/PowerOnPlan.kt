package com.idupi.app.data.lan

/**
 * Pure rules for the "Encender" flow (Hogar C2): which drivers wake over the
 * network, which TCP ports prove the TV came back, and the one-time on-TV
 * setting hint when it does not.
 *
 * Wake-on-LAN is the only way to turn a fully-off TV on from the phone; the
 * key-based power toggle needs a live session. [WOL_DRIVERS] is exactly the
 * set whose PowerOn must go through the magic packet instead of a key.
 */
object PowerOnPlan {

    val WOL_DRIVERS = setOf("lg-webos", "android-tv", "samsung-tizen")

    fun usesWakeOnLan(driverId: String?): Boolean = driverId in WOL_DRIVERS

    /**
     * Ports to probe for reachability after sending the packet: the driver's
     * control port comes up once the TV finished booting.
     */
    fun probePorts(device: LanDevice): List<Int> {
        val driverPorts = when (device.driver) {
            "lg-webos" -> listOf(3000, 3001)
            "android-tv" -> listOf(6466)
            "samsung-tizen" -> listOf(8001, 8002)
            "roku" -> listOf(8060)
            else -> emptyList()
        }
        return (driverPorts + device.ports).distinct().sorted()
    }

    /** Spanish hint for the on-TV setting that enables Wake-on-LAN, by driver. */
    fun hint(driverId: String?): String = when (driverId) {
        "lg-webos" ->
            "No encendió. En la TV activa Ajustes > Conexión > Encendido con Wi-Fi " +
                "(LG Connect Apps / Quick Start+)."
        "android-tv" ->
            "No encendió. Revisa que la TV admita Encendido por red (Wake on network) " +
                "en Ajustes > Red."
        "samsung-tizen" ->
            "No encendió. En la TV activa Ajustes > General > Red > Expertos > " +
                "Encendido por Wi-Fi."
        else ->
            "No pude encenderla por red. Revisa el ajuste de encendido por Wi-Fi de la TV."
    }

    /** No MAC yet: the TV must be on once so discovery can learn it. */
    const val NEEDS_MAC =
        "No tengo la MAC de esta TV para encenderla. Enciéndela una vez con el control " +
            "y toca Buscar para que IDUPI la aprenda."
}
