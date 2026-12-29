package com.squads.app.ui.calling

import android.view.SurfaceHolder
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import kotlin.math.abs

private const val SECOND_DRAW_MS = 50L

/**
 * Draws the last picture again once the view has taken the video's shape. A still shared screen sends few
 * pictures, so a first one drawn in the old shape could stay cropped for seconds.
 */
internal class ReshapingSink(
    private val renderer: SurfaceViewRenderer,
) : VideoSink,
    SurfaceHolder.Callback {
    private val lock = Any()
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var copy: VideoFrame? = null
    private var closed = false

    override fun onFrame(frame: VideoFrame) {
        synchronized(lock) {
            if (closed) return
            copy?.release()
            // Copy the pixels: holding the decoder's own frame would block the next one.
            copy =
                if (sameShape(frame.rotatedWidth, frame.rotatedHeight, surfaceWidth, surfaceHeight)) {
                    null
                } else {
                    frame.buffer.toI420()?.let { VideoFrame(it, frame.rotation, frame.timestampNs) }
                }
            renderer.onFrame(frame)
        }
    }

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        synchronized(lock) {
            surfaceWidth = width
            surfaceHeight = height
        }
        redraw()
        // The first draw after a resize can still use a buffer of the old size, which Android rejects.
        renderer.postDelayed(::redraw, SECOND_DRAW_MS)
    }

    private fun redraw() {
        synchronized(lock) { copy?.let(renderer::onFrame) }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            copy?.release()
            copy = null
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
}

/** True when both sizes have the same proportions, give or take the rounding to whole pixels. */
internal fun sameShape(
    width: Int,
    height: Int,
    otherWidth: Int,
    otherHeight: Int,
): Boolean {
    if (minOf(width, height, otherWidth, otherHeight) <= 0) return false
    val ratio = width.toFloat() / height * otherHeight / otherWidth
    return abs(ratio - 1f) < 0.02f
}
