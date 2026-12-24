package com.squads.app.ui.calling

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
                setEnableHardwareScaler(true)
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
        track.addSink(renderer)
        onDispose {
            runCatching { track.removeSink(renderer) }
        }
    }

    // AndroidView runs its factory only once. Replace the mounted view with its renderer.
    key(renderer) {
        AndroidView(
            factory = { renderer },
            modifier = modifier,
        )
    }
}
