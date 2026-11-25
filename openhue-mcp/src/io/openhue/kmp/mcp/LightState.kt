package io.openhue.kmp.mcp

import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.ActionActionColorTemperature
import io.openhue.kmp.model.ActionActionEffects
import io.openhue.kmp.model.ActionActionPost
import io.openhue.kmp.model.Alert
import io.openhue.kmp.model.Color
import io.openhue.kmp.model.ColorTemperature
import io.openhue.kmp.model.ColorTemperatureDelta
import io.openhue.kmp.model.ColorTemperatureDeltaAction
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.DimmingDelta
import io.openhue.kmp.model.DimmingDeltaAction
import io.openhue.kmp.model.Dynamics
import io.openhue.kmp.model.Effects
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.Gradient
import io.openhue.kmp.model.GroupedLightPut
import io.openhue.kmp.model.LightDynamics
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.LightTimedEffectsPut
import io.openhue.kmp.model.On
import io.openhue.kmp.model.Powerup
import io.openhue.kmp.model.PowerupPreset
import io.openhue.kmp.model.Signaling
import io.openhue.kmp.model.SignalingSignal
import io.openhue.kmp.model.SupportedEffects
import io.openhue.kmp.model.SupportedGradientMode
import io.openhue.kmp.model.SupportedTimedEffects
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Ranges from spec/openhue.yaml: Dimming, DimmingDelta, ColorTemperature (mirek), ColorTemperatureDelta, Signaling,
// LightTimedEffectsPut and Gradient.
internal const val MIN_MIREK = 153
internal const val MAX_MIREK = 500
private const val MAX_MIREK_DELTA = 347
private const val MAX_SIGNAL_MS = 65_534_000
private const val MAX_TIMED_EFFECT_MS = 21_600_000
private const val MIN_GRADIENT_POINTS = 2
private const val MAX_GRADIENT_POINTS = 5
private const val MAX_PERCENT = 100.0
private val PERCENT = 0.0..MAX_PERCENT

// The kelvin span that converts into MIN_MIREK..MAX_MIREK.
private const val MIN_KELVIN = 2000
private const val MAX_KELVIN = 6535

internal val EFFECTS = listOf(
    "no_effect", "sparkle", "candle", "fire", "prism", "opal", "glisten", "underwater", "cosmos", "sunbeam", "enchant",
)
private val DELTA_ACTIONS = listOf("up", "down", "stop")
private val SIGNALS = listOf("no_signal", "on_off", "on_off_color", "alternating")
private val TIMED_EFFECTS = listOf("sunrise", "sunset", "no_effect")

// segmented_palette is offered by recorded lights though the spec omits it (docs/spec-defects.md).
private val GRADIENT_MODES =
    listOf("interpolated_palette", "interpolated_palette_mirrored", "random_pixelated", "segmented_palette")
private val POWERUP_PRESETS = listOf("safety", "powerfail", "last_on_state")

/** Who a light state is for: each accepts a different subset of the arguments. */
internal enum class StateTarget(val label: String) {
    LIGHT("a light"),
    GROUP("a room or zone"),
    SCENE("a scene action"),
}

private val LIGHT_ONLY = listOf("speed", "effect", "timed_effect", "gradient", "powerup")
private val NOT_IN_SCENES =
    listOf("brightness_delta", "color_temperature_delta", "alert", "signal", "timed_effect", "powerup", "speed")
private val COLOR_SOURCES = listOf("color", "color_temperature_mirek", "color_temperature_kelvin")

internal val STATE_KEYS = listOf(
    "on", "brightness", "brightness_delta", "color", "color_temperature_mirek", "color_temperature_kelvin",
    "color_temperature_delta", "transition_ms", "speed", "alert", "signal", "effect", "timed_effect", "gradient",
    "powerup",
)

/** The JSON Schema properties for the state arguments [target] accepts. */
internal fun stateProperties(target: StateTarget): Map<String, JsonObject> {
    val delta = { what: String, value: JsonObject ->
        objectProp(
            "Change $what relative to now; stop ends a running change.",
            mapOf(
                "action" to enumProp("up, down or stop", DELTA_ACTIONS),
                "value" to value
            ),
            listOf("action"),
        )
    }
    val all = basicStateProperties(delta) + effectStateProperties()
    return all.filterKeys { key ->
        when (target) {
            StateTarget.LIGHT -> true
            StateTarget.GROUP -> key !in LIGHT_ONLY
            StateTarget.SCENE -> key !in NOT_IN_SCENES
        }
    }
}

private fun basicStateProperties(delta: (String, JsonObject) -> JsonObject): Map<String, JsonObject> = mapOf(
    "on" to boolProp("true to turn on, false to turn off."),
    "brightness" to numberProp("Brightness in percent.", 0.0, MAX_PERCENT),
    "brightness_delta" to delta("brightness, in percent", numberProp("How far", 0.0, MAX_PERCENT)),
    "color" to colorSchema(),
    "color_temperature_mirek" to intProp(
        "White color temperature in mirek: lower is cooler.",
        MIN_MIREK,
        MAX_MIREK
    ),
    "color_temperature_kelvin" to intProp(
        "White color temperature in kelvin, 2000 (warm) to 6535 (cool).",
        MIN_KELVIN,
        MAX_KELVIN
    ),
    "color_temperature_delta" to delta("color temperature, in mirek", intProp("How far", 0, MAX_MIREK_DELTA)),
    "transition_ms" to intProp("How long the change takes, in milliseconds.", 0),
    "speed" to numberProp("Speed of a dynamic effect or palette, 0 to 1.", 0.0, 1.0),
)

private fun effectStateProperties(): Map<String, JsonObject> = mapOf(
    "alert" to enumProp("breathe: pulse once so people can find the light.", listOf("breathe")),
    "signal" to objectProp(
        "Signal for a while: on_off blinks, on_off_color blinks one color, alternating switches two colors.",
        mapOf(
            "type" to enumProp("The signal, or no_signal to stop one.", SIGNALS),
            "duration_ms" to intProp("How long to signal.", 0, MAX_SIGNAL_MS),
            "colors" to arrayProp("1 color for on_off_color, 2 for alternating.", colorSchema(), 1, 2),
        ),
        listOf("type"),
    ),
    "effect" to enumProp("A light effect, or no_effect to stop one. Not every light has every effect.", EFFECTS),
    "timed_effect" to objectProp(
        "A sunrise or sunset over a duration, or no_effect to stop one.",
        mapOf(
            "effect" to enumProp("Which", TIMED_EFFECTS),
            "duration_ms" to intProp("Up to 6 hours.", 0, MAX_TIMED_EFFECT_MS)
        ),
        listOf("effect"),
    ),
    "gradient" to objectProp(
        "Colors along a gradient light strip.",
        mapOf(
            "colors" to arrayProp("2 to 5 colors.", colorSchema(), MIN_GRADIENT_POINTS, MAX_GRADIENT_POINTS),
            "mode" to enumProp("How the colors spread.", GRADIENT_MODES),
        ),
        listOf("colors"),
    ),
    "powerup" to enumProp(
        "What the light does when power returns: safety (bright warm white), powerfail (as before the power cut) " +
            "or last_on_state.",
        POWERUP_PRESETS,
    ),
)

/** The state arguments in [args], checked for [target]; every argument maps to exactly one spec field. */
internal class LightState private constructor(private val args: JsonObject, private val target: StateTarget) {
    val on = args.optBoolean("on")?.let { On(on = it) }
    val dimming = args.optDouble("brightness", PERCENT)?.let { Dimming(brightness = it) }
    val dimmingDelta = args.optObject("brightness_delta")?.let { d ->
        DimmingDelta(
            action = DimmingDeltaAction(d.enumOf("brightness_delta.action", DELTA_ACTIONS)),
            brightnessDelta = d.optDouble("value", PERCENT)
        )
    }
    val colorTemperatureDelta = args.optObject("color_temperature_delta")?.let { d ->
        ColorTemperatureDelta(
            action = ColorTemperatureDeltaAction(d.enumOf("color_temperature_delta.action", DELTA_ACTIONS)),
            mirekDelta = d.optInt("value", 0..MAX_MIREK_DELTA),
        )
    }
    val xy: GamutPosition? = args["color"]?.let { parseColor("color", it) }
    val mirek: Int? = args.optInt("color_temperature_mirek", MIN_MIREK..MAX_MIREK)
        ?: args.optInt("color_temperature_kelvin")?.let { kelvin ->
            HueColor.kelvinToMirek(kelvin).also {
                require(it in MIN_MIREK..MAX_MIREK) {
                    "color_temperature_kelvin must be from 2000 to 6535 (153 to 500 mirek)"
                }
            }
        }
    val transitionMs = args.optInt("transition_ms", 0..Int.MAX_VALUE)
    val speed = args.optDouble("speed", 0.0..1.0)
    val alert = args.optEnum("alert", listOf("breathe"))?.let { Alert(action = it) }
    val signaling = args.optObject("signal")?.let(::signal)
    val effect = args.optEnum("effect", EFFECTS)
    val timedEffect = args.optObject("timed_effect")?.let { t ->
        val which = t.enumOf("timed_effect.effect", TIMED_EFFECTS)
        val duration = t.optInt("duration_ms", 0..MAX_TIMED_EFFECT_MS)
        require(which == "no_effect" || duration != null) { "timed_effect needs duration_ms for a sunrise or sunset" }
        LightTimedEffectsPut(effect = SupportedTimedEffects(which), duration = duration)
    }
    val gradient = args.optObject("gradient")?.let { g ->
        val colors = g.optArray("colors") ?: throw IllegalArgumentException("gradient needs colors")
        require(colors.size in MIN_GRADIENT_POINTS..MAX_GRADIENT_POINTS) { "gradient needs 2 to 5 colors" }
        Gradient(
            points = colors.mapIndexed { i, c -> pointOf(parseColor("gradient.colors[$i]", c)) },
            mode = g.optEnum("mode", GRADIENT_MODES)?.let(::SupportedGradientMode),
        )
    }
    val powerup = args.optEnum("powerup", POWERUP_PRESETS)?.let { Powerup(preset = PowerupPreset(it)) }

    init {
        val refused = when (target) {
            StateTarget.LIGHT -> emptyList()
            StateTarget.GROUP -> LIGHT_ONLY
            StateTarget.SCENE -> NOT_IN_SCENES
        }.filter { it in args }
        require(refused.isEmpty()) { "${refused.joinToString()} cannot be set on ${target.label}" }
        val colors = COLOR_SOURCES.filter { it in args }
        require(colors.size <= 1) {
            "give one of ${colors.joinToString()}, not several: a light shows one color at a time"
        }
    }

    val isEmpty get() = STATE_KEYS.none { it in args }

    /**
     * Whether this state only shows on a light that is on: the bridge accepts brightness, color and effects for an
     * off light with no error and drops them (seen twice on firmware 1978688000).
     */
    val needsOn: Boolean
        get() = on == null &&
            listOf(dimming, dimmingDelta, xy, mirek, colorTemperatureDelta, effect, gradient).any { it != null }

    private fun dynamics() = transitionMs?.let { Dynamics(duration = it) }

    fun toLightPut() = LightPut(
        on = on,
        dimming = dimming,
        dimmingDelta = dimmingDelta,
        colorTemperature = mirek?.let { ColorTemperature(mirek = it) },
        colorTemperatureDelta = colorTemperatureDelta,
        color = xy?.let { Color(xy = it) },
        dynamics = if (transitionMs != null || speed != null) LightDynamics(
            duration = transitionMs,
            speed = speed
        ) else null,
        alert = alert,
        signaling = signaling,
        gradient = gradient,
        effects = effect?.let { Effects(effect = SupportedEffects(it)) },
        timedEffects = timedEffect,
        powerup = powerup,
    )

    fun toGroupedLightPut() = GroupedLightPut(
        on = on,
        dimming = dimming,
        dimmingDelta = dimmingDelta,
        colorTemperature = mirek?.let { ColorTemperature(mirek = it) },
        colorTemperatureDelta = colorTemperatureDelta,
        color = xy?.let { Color(xy = it) },
        alert = alert,
        signaling = signaling,
        dynamics = dynamics(),
    )

    fun toSceneAction() = ActionActionPost(
        on = on,
        dimming = dimming,
        color = xy?.let { Color(xy = it) },
        colorTemperature = mirek?.let { ActionActionColorTemperature(mirek = it) },
        gradient = gradient,
        effects = effect?.let { ActionActionEffects(effect = SupportedEffects(it)) },
        dynamics = dynamics(),
    )

    private fun signal(s: JsonObject): Signaling {
        val type = s.enumOf("signal.type", SIGNALS)
        val colors =
            s.optArray("colors").orEmpty().mapIndexed { i, c -> Color(xy = parseColor("signal.colors[$i]", c)) }
        val needed = when (type) {
            "on_off_color" -> 1
            "alternating" -> 2
            else -> 0
        }
        require(colors.size == needed) { "signal $type takes $needed color${if (needed == 1) "" else "s"}" }
        val duration = s.optInt("duration_ms", 0..MAX_SIGNAL_MS)
        require(type == "no_signal" || duration != null) { "signal $type needs duration_ms" }
        return Signaling(signal = SignalingSignal(type), duration = duration, color = colors.ifEmpty { null })
    }

    companion object {
        fun of(args: JsonObject, target: StateTarget) = LightState(args, target)
    }
}

private fun JsonObject.enumOf(name: String, values: List<String>): String =
    optEnum(name.substringAfterLast('.'), values) ?: throw IllegalArgumentException("$name is required")

/** A gradient point as the bridge takes it: `{color: {xy}}` (see docs/spec-defects.md). */
private fun pointOf(xy: GamutPosition): JsonObject = buildJsonObject {
    put(
        "color",
        buildJsonObject {
            put(
                "xy",
                buildJsonObject {
                    put("x", xy.x)
                    put("y", xy.y)
                },
            )
        },
    )
}
