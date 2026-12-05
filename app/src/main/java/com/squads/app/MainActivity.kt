package com.squads.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.squads.app.data.calendar.CalendarSyncScheduler
import com.squads.app.ui.SquadsApp
import com.squads.app.ui.theme.SquadsTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var calendarSync: CalendarSyncScheduler

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            SquadsTheme {
                SquadsApp()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        calendarSync.onAppStart()
    }
}
