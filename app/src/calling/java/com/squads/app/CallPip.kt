package com.squads.app

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import com.squads.app.calling.CallPhase
import com.squads.app.viewmodel.CallViewModel

@Composable
internal fun rememberCallPip(model: CallViewModel): Boolean {
    val activity = LocalActivity.current as? ComponentActivity ?: return false
    if (!remember(activity) { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }) return false
    val state by model.uiState.collectAsState()
    val streams by model.remoteVideoStreams.collectAsState()
    var pip by remember(activity) { mutableStateOf(activity.isInPictureInPictureMode) }
    val eligible =
        state.phase is CallPhase.Connected &&
            !state.isMinimized &&
            (state.isCameraOn || streams.any { it.mid in state.subscribedRemoteMids })
    DisposableEffect(activity) {
        val listener =
            Consumer<PictureInPictureModeChangedInfo> {
                pip = it.isInPictureInPictureMode
                Log.d("CallPip", "PiP active=$pip")
            }
        activity.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity.removeOnPictureInPictureModeChangedListener(listener) }
    }
    DisposableEffect(activity, eligible) {
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) {
            activity.setPictureInPictureParams(params.setAutoEnterEnabled(eligible).build())
        }
        val leave =
            Runnable {
                if (eligible && Build.VERSION.SDK_INT < 31 && !activity.isFinishing) {
                    runCatching { activity.enterPictureInPictureMode(params.build()) }
                }
            }
        activity.addOnUserLeaveHintListener(leave)
        onDispose {
            activity.removeOnUserLeaveHintListener(leave)
            if (Build.VERSION.SDK_INT >= 31 && eligible && !activity.isDestroyed) {
                activity.setPictureInPictureParams(params.setAutoEnterEnabled(false).build())
            }
        }
    }
    LaunchedEffect(pip, state.phase) {
        if (pip && (state.phase is CallPhase.Idle || state.phase is CallPhase.Ended)) activity.moveTaskToBack(true)
    }
    return pip
}
