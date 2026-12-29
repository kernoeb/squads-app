package com.squads.app.ui.calling

import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Compose wrapper around WebRTC [SurfaceViewRenderer] with safe EGL init, sink attach,
 * first-frame callback, and release.
 */
@Composable
fun VideoRendererView(
    track: VideoTrack,
    eglContext: EglBase.Context,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    zOrderMediaOverlay: Boolean = false,
    scalingType: RendererCommon.ScalingType = RendererCommon.ScalingType.SCALE_ASPECT_FILL,
    onFirstFrameRendered: () -> Unit = {},
) {
    val context = LocalContext.current
    val currentOnFirstFrame by rememberUpdatedState(onFirstFrameRendered)
    val renderer =
        remember(context, eglContext) {
            SurfaceViewRenderer(context).apply {
                init(
                    eglContext,
                    object : RendererCommon.RendererEvents {
                        override fun onFirstFrameRendered() {
                            post { currentOnFirstFrame() }
                        }

                        override fun onFrameResolutionChanged(
                            videoWidth: Int,
                            videoHeight: Int,
                            rotation: Int,
                        ) = Unit
                    },
                )
                // The hardware scaler resizes the surface with each video size, which shows as a brief zoom.
                setEnableHardwareScaler(false)
                setZOrderMediaOverlay(zOrderMediaOverlay)
            }
        }

    // Compose disposes effects in reverse order: detach the sink before releasing EGL.
    DisposableEffect(renderer) {
        onDispose {
            runCatching { renderer.release() }
        }
    }

    DisposableEffect(renderer, track, mirror, scalingType) {
        renderer.setMirror(mirror)
        renderer.setScalingType(scalingType)
        val reshaping = if (scalingType == RendererCommon.ScalingType.SCALE_ASPECT_FIT) ReshapingSink(renderer) else null
        reshaping?.let(renderer.holder::addCallback)
        val sink = reshaping ?: renderer
        // The call can end and dispose the track just before this view appears.
        runCatching { track.addSink(sink) }
        onDispose {
            runCatching { track.removeSink(sink) }
            reshaping?.let(renderer.holder::removeCallback)
            reshaping?.close()
        }
    }

    // AndroidView runs its factory only once. Replace the mounted view with its renderer.
    key(renderer) {
        AndroidView(
            factory = { renderer },
            // The renderer crops the video to its own shape, so to show all of it the view must take the video's shape.
            modifier = if (scalingType == RendererCommon.ScalingType.SCALE_ASPECT_FIT) modifier.wrapContentSize() else modifier,
        )
    }
}
