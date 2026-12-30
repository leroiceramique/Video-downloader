package com.videodownloader.app.ui.nav

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.screens.HistoryScreen
import com.videodownloader.app.ui.screens.HomeScreen

// ═══════════════════════════════════════════════════════════════
// التنقل الرئيسي: الرئيسية · السجل
// لا توجد شاشة إعدادات داخل التطبيق إطلاقاً — قرار التوزيع:
// الإعدادات الإدارية والفنية عبر لوحة الويب الخادمية حصراً،
// والتطبيق للمستخدمين النهائيين بلا أي أدوات تحكم (حتى لا تظهر
// إعدادات التحكم لمن يستلم نسخة التطبيق).
// مظهر التطبيق (فاتح/داكن) متاح كتبديل صغير داخل شاشة السجل.
// ═══════════════════════════════════════════════════════════════

@Composable
fun AppNav(vm: MainViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavTab("الرئيسية", "home", Icons.Filled.Home, navController, currentRoute)
                NavTab("السجل", "history", Icons.Filled.History, navController, currentRoute)
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding)
        ) {
            composable("home") { HomeScreen(vm) }
            composable("history") { HistoryScreen(vm) }
        }
    }
}

@Composable
private fun RowScope.NavTab(
    label: String,
    route: String,
    icon: ImageVector,
    navController: NavHostController,
    currentRoute: String?
) {
    NavigationBarItem(
        selected = currentRoute == route,
        onClick = {
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        },
        icon = { Icon(icon, contentDescription = label) },
        label = { Text(label) }
    )
}
