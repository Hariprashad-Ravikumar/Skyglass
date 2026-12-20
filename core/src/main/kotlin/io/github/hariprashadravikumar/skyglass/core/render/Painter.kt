package io.github.hariprashadravikumar.skyglass.core.render

/**
 * The drawing surface the sky renderer talks to. Android implements it with Canvas,
 * the desktop preview with Java2D. Colours are ARGB ints. Sizes are in pixels.
 */
interface Painter {
    val width: Int
    val height: Int
    /** Pixels per density-independent pixel (1 on desktop, about 2.6 on a phone). */
    val density: Float

    fun clear(color: Int)

    /** Triangles with one colour per vertex: [xy] holds x,y pairs, [colors] one ARGB per vertex. */
    fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int)

    /** Line segments: [xy] holds x0,y0,x1,y1 groups; [floatCount] is the number of floats used. */
    fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float)

    /** Round dots of one size and colour: [xy] holds x,y pairs. */
    fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int)

    /** Soft radial glow fading from [color] at the centre to transparent at [radius]. */
    fun glow(x: Float, y: Float, radius: Float, color: Int)

    fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float = 1f)

    fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float = 1f)

    /** Filled polygon from x,y pairs. */
    fun polygon(xy: FloatArray, pointCount: Int, color: Int)

    /** Draws text with its baseline at [y]. [align]: -1 left, 0 centre, 1 right. */
    fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int = -1, bold: Boolean = false)

    fun textWidth(text: String, size: Float, bold: Boolean = false): Float

    /**
     * Draws a square ARGB image ([size] x [size] pixels, not premultiplied) centred on ([x], [y]),
     * scaled to [drawSize] pixels across and turned clockwise by [rotationDeg].
     * [slot] identifies the picture (one per body) and [version] changes whenever the pixels do,
     * so an implementation can keep an uploaded copy and skip re-uploading unchanged images.
     */
    fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int)

    /**
     * The renderer will not draw [slot]'s current picture again: an implementation that keeps
     * a copy per slot may drop it. A later [image] call for the slot starts afresh.
     */
    fun release(slot: Int) {}
}
