package com.idupi.app.data.lan

/**
 * When to show the OUI brand in Hogar (C3): only when the friendly name is
 * cryptic ("XP1GE", "GoogleTV0657") or the device only has its IP as a name.
 * A readable name ("LG webOS TV E533") already says the brand.
 */
object VendorLabel {

    /** "Marca: LG", "Marca: MAC privada (teléfono o PC)", or null to hide it. */
    fun brandLine(device: LanDevice): String? {
        val vendor = device.vendor?.takeIf { it.isNotBlank() } ?: return null
        if (!isCryptic(device.name, device.ip)) return null
        return "Marca: $vendor"
    }

    /**
     * True for an OEM string: no spaces and at least one digit ("XP1GE"), an
     * empty name, or the IP repeated as the name.
     */
    fun isCryptic(name: String, ip: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty() || clean == ip) return true
        if (clean.contains(' ')) return false
        return clean.any { it.isDigit() }
    }
}
