package io.github.hariprashadravikumar.skyglass.core.render

/**
 * The scenery drawn around the horizon. Every landscape is generated from formulas (no
 * pictures), is the same every night so it feels like a place, and is lit by the Sun and the Moon.
 */
enum class Landscape(
    /** Short name for a picker. */
    val label: String,
    /** One line describing the scene, for a picker's subtitle. */
    val description: String,
    /** False only for the see-through ground, which leaves objects below the horizon visible. */
    val opaque: Boolean = true,
) {
    FOREST("Forest", "Rolling hills and a tree line"),
    MOUNTAINS("Mountains", "Snow-capped ridges fading into the haze"),
    OCEAN("Ocean", "A flat sea horizon that mirrors the Sun and Moon"),
    DESERT("Desert", "Low dunes and distant rock buttes"),
    CITY("City", "A distant skyline with lit windows at night"),
    NONE_TRANSPARENT("Transparent", "A faint tint, so the sky below the horizon shows through", opaque = false);

    /**
     * Altitude in degrees of the top of the scenery at an azimuth (degrees east of north):
     * anything lower is hidden behind it. Zero for the ocean and the transparent ground.
     */
    fun skylineAltitude(azDeg: Double): Double = Terrain.skyline(this, azDeg)
}
