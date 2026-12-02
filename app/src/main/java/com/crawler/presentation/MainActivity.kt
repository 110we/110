package com.crawler.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.BottomNavigation
import androidx.compose.material.BottomNavigationItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.lifecycleScope
import com.crawler.presentation.ui.navigation.NavigationGraph
import com.crawler.presentation.ui.navigation.buildGraph
import com.crawler.presentation.ui.theme.CrawlerTheme
import com.crawler.presentation.viewmodel.CrawlViewModel
import com.crawler.presentation.viewmodel.PermissionViewModel
import com.crawler.presentation.viewmodel.SettingsViewModel
import com.crawler.presentation.viewmodel.TaskViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val taskViewModel: TaskViewModel by viewModels()
    private val crawlViewModel: CrawlViewModel by viewModels()
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val permissionViewModel: PermissionViewModel by viewModels()

    private val crawlBroadcastReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            when (intent?.action) {
                com.crawler.background.CrawlForegroundService.ACTION_PROGRESS -> {
                    val progress = androidx.core.content.IntentCompat.getParcelableExtra(
                        intent,
                        com.crawler.background.CrawlForegroundService.EXTRA_PROGRESS,
                        com.crawler.domain.model.CrawlProgress::class.java
                    )
                    progress?.let { crawlViewModel.updateProgress(it) }
                }
                com.crawler.background.CrawlForegroundService.ACTION_COMPLETED -> {
                    val summary = intent.getStringExtra(com.crawler.background.CrawlForegroundService.EXTRA_SUMMARY) ?: ""
                    crawlViewModel.onCrawlCompleted(summary)
                    taskViewModel.loadTasks()
                }
                com.crawler.background.CrawlForegroundService.ACTION_ERROR -> {
                    val error = intent.getStringExtra(com.crawler.background.CrawlForegroundService.EXTRA_ERROR) ?: "爬取失败"
                    crawlViewModel.onCrawlError(error)
                    taskViewModel.loadTasks()
                }
                com.crawler.background.CrawlForegroundService.ACTION_STOPPED -> {
                    crawlViewModel.onCrawlStopped()
                    taskViewModel.loadTasks()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 在 onCreate 注册并在 onDestroy 反注册，避免在 Compose 重组期间重复注册导致泄漏
        val filter = android.content.IntentFilter().apply {
            addAction(com.crawler.background.CrawlForegroundService.ACTION_PROGRESS)
            addAction(com.crawler.background.CrawlForegroundService.ACTION_COMPLETED)
            addAction(com.crawler.background.CrawlForegroundService.ACTION_ERROR)
            addAction(com.crawler.background.CrawlForegroundService.ACTION_STOPPED)
        }
        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this)
            .registerReceiver(crawlBroadcastReceiver, filter)

        enableEdgeToEdge()
        setContent {
            CrawlerTheme {
                val navController = rememberNavController()

                NavHost(navController, startDestination = NavigationGraph.ROOT) {
                    buildGraph(
                        navController = navController,
                        onTaskClick = { taskId ->
                            navController.navigate(NavigationGraph.RESULTS + "/$taskId")
                        },
                        onNewTask = {
                            navController.navigate(NavigationGraph.TASK_EDITOR + "/new")
                        },
                        onEditTask = { taskId ->
                            navController.navigate(NavigationGraph.TASK_EDITOR + "/$taskId")
                        },
                        onRuleBuilder = { taskId ->
                            navController.navigate(NavigationGraph.RULE_BUILDER + "/$taskId")
                        },
                        onResults = { taskId ->
                            navController.navigate(NavigationGraph.RESULTS + "/$taskId")
                        },
                        onSettings = {
                            navController.navigate(NavigationGraph.SETTINGS)
                        },
                        onPermissions = {
                            navController.navigate(NavigationGraph.PERMISSIONS)
                        },
                        onAdbStatus = {
                            navController.navigate(NavigationGraph.ADB_STATUS)
                        },
                        onHistory = {
                            navController.navigate(NavigationGraph.HISTORY)
                        }
                    )
                }

                // 底部导航栏
                val navBackStackEntry = navController.getBackStackEntry(NavigationGraph.ROOT)
                val currentRoute = navBackStackEntry.destination.route

                BottomNavigation {
                    val items: List<Triple<String, String, ImageVector>> = listOf(
                        Triple(NavigationGraph.ROOT, "任务", Icons.Filled.Home),
                        Triple(NavigationGraph.RESULTS, "结果", Icons.Filled.DateRange),
                        Triple(NavigationGraph.SETTINGS, "设置", Icons.Filled.Settings)
                    )
                    items.forEach { (route, label, icon) ->
                        val selected = currentRoute?.startsWith(route) == true
                        BottomNavigationItem(
                            icon = { Icon(icon, contentDescription = label) },
                            label = { Text(label) },
                            selected = selected,
                            onClick = {
                                if (!selected) {
                                    navController.navigate(route) {
                                        popUpTo(navController.graph.id) { saveState = true }
                                        launchSingleTop = true
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this)
            .unregisterReceiver(crawlBroadcastReceiver)
        super.onDestroy()
    }

    private fun enableEdgeToEdge() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }
}