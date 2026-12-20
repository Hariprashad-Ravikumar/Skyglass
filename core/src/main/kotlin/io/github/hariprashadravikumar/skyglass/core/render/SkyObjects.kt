package io.github.hariprashadravikumar.skyglass.core.render

import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.data.Constellation
import io.github.hariprashadravikumar.skyglass.core.data.DeepSkyObject

/** Something the user can select, search for and read about. */
sealed class SkyObjectRef {
    data class Star(val index: Int) : SkyObjectRef()
    data class Planet(val body: SolarBody) : SkyObjectRef()
    data class Dso(val obj: DeepSkyObject) : SkyObjectRef()
    data class ConstellationRef(val constellation: Constellation) : SkyObjectRef()
}

/** What to draw. Kept as plain vars so the app can bind switches straight to it. */
class SkySettings {
    var constellationLines = true
    var constellationNames = true
    var constellationBoundaries = false
    var starNames = true
    var deepSky = true
    var deepSkyLabels = true
    /**
     * Draw galaxies, nebulae and clusters as they look in a telescope or a long exposure, under
     * their symbols, once they are large enough on screen.
     */
    var deepSkyImages = true
    var milkyWay = true
    var atmosphere = true
    var ground = true
    /** Which scenery stands on the horizon when [ground] is on. */
    var landscape = Landscape.FOREST
    var cardinalPoints = true
    var altAzGrid = false
    var equatorialGrid = false
    var ecliptic = false
    var celestialEquator = false
    var meridian = false
    var planetLabels = true
    /** Star size multiplier set by the user. */
    var starScale = 1.0f
    /** Bortle class 1 (pristine) to 9 (inner city). */
    var bortle = 4
    /** Extra magnitudes added to the automatic limit. */
    var magnitudeBoost = 0.0f
    /**
     * Let stars low in the sky scintillate. Off by default because it needs a new frame every
     * moment; when on, the colour and brightness flicker follows [SkySnapshot.utcMillis].
     */
    var twinkle = false
}

/**
 * True when the ground is opaque, so objects below the horizon are hidden. The transparent
 * landscape only tints the ground, so stars below the horizon stay visible through it.
 */
val SkySettings.hidesBelowHorizon: Boolean
    get() = ground && landscape.opaque
