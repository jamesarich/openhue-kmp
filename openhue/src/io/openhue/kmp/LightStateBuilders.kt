@file:MustUseReturnValues

package io.openhue.kmp

import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.Color
import io.openhue.kmp.model.ColorTemperature
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.Dynamics
import io.openhue.kmp.model.Effects
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.GroupedLightPut
import io.openhue.kmp.model.LightColorGamut
import io.openhue.kmp.model.LightDynamics
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.On
import io.openhue.kmp.model.SupportedEffects
import kotlin.time.Duration

/** Builds a [LightPut] setting only the fields assigned in [block]. */
public fun lightPut(block: LightPutBuilder.() -> Unit): LightPut = LightPutBuilder().apply(block).build()

/** Builds a [GroupedLightPut] setting only the fields assigned in [block]. */
public fun groupedLightPut(block: GroupedLightPutBuilder.() -> Unit): GroupedLightPut =
    GroupedLightPutBuilder().apply(block).build()

/** DSL receiver for [lightPut]. Only fields that are assigned appear in the serialized request. */
@HueDsl
public class LightPutBuilder internal constructor() {
    /** Whether the light should be on or off. */
    public var on: Boolean? = null

    /** Brightness in percent (`0.0..100.0`). */
    public var brightness: Double? = null

    /** Target CIE 1931 `xy` chromaticity. */
    public var color: GamutPosition? = null

    /** Target color temperature in mirek (must be positive). */
    public var colorTemperatureMirek: Int? = null

    /** Transition duration for the change (non-negative, fits in 32-bit milliseconds). */
    public var transitionDuration: Duration? = null

    /** Effect to run on the light. */
    public var effect: SupportedEffects? = null

    /** Sets [color] from an sRGB hex string (`#rrggbb` or `#rgb`), optionally clamped to [gamut]. */
    public fun colorHex(hex: String, gamut: LightColorGamut? = null) {
        color = clampOrKeep(HueColor.fromHex(hex), gamut)
    }

    /** Sets [color] from sRGB channels (`0..255`), optionally clamped to [gamut]. */
    public fun colorRgb(red: Int, green: Int, blue: Int, gamut: LightColorGamut? = null) {
        color = clampOrKeep(HueColor.fromRgb(red, green, blue), gamut)
    }

    /** Sets [color] from a named color in [HueColor.names], optionally clamped to [gamut]. */
    public fun colorName(name: String, gamut: LightColorGamut? = null) {
        val xy = HueColor.named(name) ?: throw IllegalArgumentException("unknown color name \"$name\"")
        color = clampOrKeep(xy, gamut)
    }

    /** Sets [colorTemperatureMirek] from [kelvin]. */
    public fun colorTemperatureKelvin(kelvin: Int) {
        colorTemperatureMirek = HueColor.kelvinToMirek(kelvin)
    }

    internal fun build(): LightPut = LightPut(
        on = on?.let { On(on = it) },
        dimming = brightness?.let { Dimming(brightness = validateBrightness(it)) },
        color = color?.let { Color(xy = it) },
        colorTemperature = colorTemperatureMirek?.let { ColorTemperature(mirek = validateMirek(it)) },
        dynamics = transitionDuration?.let { LightDynamics(duration = validateTransitionMs(it)) },
        effects = effect?.let { Effects(effect = it) },
    )
}

/** DSL receiver for [groupedLightPut]. Only fields that are assigned appear in the serialized request. */
@HueDsl
public class GroupedLightPutBuilder internal constructor() {
    /** Whether the group's lights should be on or off. */
    public var on: Boolean? = null

    /** Brightness in percent (`0.0..100.0`). */
    public var brightness: Double? = null

    /** Target CIE 1931 `xy` chromaticity. */
    public var color: GamutPosition? = null

    /** Target color temperature in mirek (must be positive). */
    public var colorTemperatureMirek: Int? = null

    /** Transition duration for the change (non-negative, fits in 32-bit milliseconds). */
    public var transitionDuration: Duration? = null

    /** Sets [color] from an sRGB hex string (`#rrggbb` or `#rgb`), optionally clamped to [gamut]. */
    public fun colorHex(hex: String, gamut: LightColorGamut? = null) {
        color = clampOrKeep(HueColor.fromHex(hex), gamut)
    }

    /** Sets [color] from sRGB channels (`0..255`), optionally clamped to [gamut]. */
    public fun colorRgb(red: Int, green: Int, blue: Int, gamut: LightColorGamut? = null) {
        color = clampOrKeep(HueColor.fromRgb(red, green, blue), gamut)
    }

    /** Sets [color] from a named color in [HueColor.names], optionally clamped to [gamut]. */
    public fun colorName(name: String, gamut: LightColorGamut? = null) {
        val xy = HueColor.named(name) ?: throw IllegalArgumentException("unknown color name \"$name\"")
        color = clampOrKeep(xy, gamut)
    }

    /** Sets [colorTemperatureMirek] from [kelvin]. */
    public fun colorTemperatureKelvin(kelvin: Int) {
        colorTemperatureMirek = HueColor.kelvinToMirek(kelvin)
    }

    internal fun build(): GroupedLightPut = GroupedLightPut(
        on = on?.let { On(on = it) },
        dimming = brightness?.let { Dimming(brightness = validateBrightness(it)) },
        color = color?.let { Color(xy = it) },
        colorTemperature = colorTemperatureMirek?.let { ColorTemperature(mirek = validateMirek(it)) },
        dynamics = transitionDuration?.let { Dynamics(duration = validateTransitionMs(it)) },
    )
}

private const val MAX_BRIGHTNESS = 100.0

private fun clampOrKeep(xy: GamutPosition, gamut: LightColorGamut?): GamutPosition =
    if (gamut != null) HueColor.clampToGamut(xy, gamut) else xy

private fun validateBrightness(brightness: Double): Double {
    require(brightness in 0.0..MAX_BRIGHTNESS) { "brightness must be within 0..100, was $brightness" }
    return brightness
}

private fun validateMirek(mirek: Int): Int {
    require(mirek > 0) { "mirek must be positive, was $mirek" }
    return mirek
}

private fun validateTransitionMs(duration: Duration): Int {
    require(!duration.isNegative()) { "transitionDuration must not be negative, was $duration" }
    val ms = duration.inWholeMilliseconds
    require(ms <= Int.MAX_VALUE) { "transitionDuration exceeds maximum supported milliseconds: $duration" }
    return ms.toInt()
}
