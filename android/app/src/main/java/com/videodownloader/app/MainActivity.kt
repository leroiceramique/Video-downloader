package com.videodownloader.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.nav.AppNav
import com.videodownloader.app.ui.theme.VideoDownloaderTheme

// ═══════════════════════════════════════════════════════════════
// نقطة الدخول — واجهة عربية RTL بالكامل عبر Compose
// ═══════════════════════════════════════════════════════════════

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val themeMode by vm.themeMode.collectAsState()
            VideoDownloaderTheme(themeMode) {
                AppNav(vm)
            }
        }
    }
}
