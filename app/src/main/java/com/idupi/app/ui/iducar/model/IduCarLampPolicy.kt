package com.idupi.app.ui.iducar.model

/** How a lamp material glows when the car's lights are on (night). */
internal enum class IduCarLampGlow { HEADLIGHT, FOG, TAIL, OFF }

/**
 * Decides which lamp materials glow, and in which colour.
 *
 * The Celerio export puts every exterior lamp, front and rear, in one
 * "light_head_" group. Its lens, frosted glass and bulb materials span both
 * ends of the car, so the group name alone would paint the tail lamps with
 * headlight white. The material name decides instead:
 * - red glass and brake parts glow red (tail lamps);
 * - bulbs glow white (warm headlights, cool fog lamps);
 * - outer lenses, frosted glass, reflectors and amber indicators stay dark,
 *   because they cover both ends or are not lit at night.
 */
internal object IduCarLampPolicy {

    /**
     * [group] is the light_* prefix without "light_" and the trailing
     * underscore ("head", "fog" or "brake"); [materialName] is the glTF
     * material name.
     */
    fun glow(group: String, materialName: String): IduCarLampGlow {
        val name = materialName.lowercase()
        return when {
            "orange" in name -> IduCarLampGlow.OFF
            "reflector" in name -> IduCarLampGlow.OFF
            "frost" in name || "froast" in name -> IduCarLampGlow.OFF
            "glass_light" in name -> IduCarLampGlow.OFF
            "red" in name || "brake" in name || "breaklight" in name -> IduCarLampGlow.TAIL
            "bulb" in name -> if (group == "fog") IduCarLampGlow.FOG else IduCarLampGlow.HEADLIGHT
            group == "brake" -> IduCarLampGlow.TAIL
            else -> IduCarLampGlow.OFF
        }
    }

    /** Linear emissive colour for [glow]; black when the lights are off. */
    fun emissive(glow: IduCarLampGlow, lightsOn: Boolean): FloatArray {
        if (!lightsOn) return floatArrayOf(0f, 0f, 0f)
        return when (glow) {
            IduCarLampGlow.HEADLIGHT -> floatArrayOf(1.0f, 0.93f, 0.78f)
            IduCarLampGlow.FOG -> floatArrayOf(0.55f, 0.62f, 0.72f)
            IduCarLampGlow.TAIL -> floatArrayOf(0.65f, 0.04f, 0.03f)
            IduCarLampGlow.OFF -> floatArrayOf(0f, 0f, 0f)
        }
    }
}
