package com.crawler.presentation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.BottomNavigation
import androidx.compose.material.BottomNavigationItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.IntentCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.crawler.background.CrawlForegroundService
import com.crawler.domain.model.CrawlProgress
import com.crawler.presentation.ui.navigation.NavigationGraph
import com.crawler.presentation.ui.navigation.buildGraph
import com.crawler.presentation.ui.theme.CrawlerTheme
import com.crawler.presentation.viewmodel.CrawlViewModel
import com.crawler.presentation.viewmodel.TaskViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val taskViewModel: TaskViewModel by viewModels()
    private val crawlViewModel: CrawlViewModel by viewModels()

    private val crawlBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                CrawlForegroundService.ACTION_PROGRESS -> {
                    val progress = IntentCompat.getParcelableExtra(
                        intent,
                        CrawlForegroundService.EXTRA_PROGRESS,
                        CrawlProgress::class.java
                    )
                    progress?.let { crawlViewModel.updateProgress(it) }
                }
                CrawlForegroundService.ACTION_COMPLETED -> {
                    val summary = intent.getStringExtra(CrawlForegroundService.EXTRA_SUMMARY) ?: ""
                    crawlViewModel.onCrawlCompleted(summary)
                    taskViewModel.loadTasks()
                }
                CrawlForegroundService.ACTION_ERROR -> {
                    val error = intent.getStringExtra(CrawlForegroundService.EXTRA_ERROR) ?: "爬取失败"
                    crawlViewModel.onCrawlError(error)
                    taskViewModel.loadTasks()
                }
                CrawlForegroundService.ACTION_STOPPED -> {
                    crawlViewModel.onCrawlStopped()
                    taskViewModel.loadTasks()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 在 onCreate 注册并在 onDestroy 反注册，避免在 Compose 重组期间重复注册导致泄漏
        val filter = IntentFilter().apply {
            addAction(CrawlForegroundService.ACTION_PROGRESS)
            addAction(CrawlForegroundService.ACTION_COMPLETED)
            addAction(CrawlForegroundService.ACTION_ERROR)
            addAction(CrawlForegroundService.ACTION_STOPPED)
        }
        LocalBroadcastManager.getInstance(this)
            .registerReceiver(crawlBroadcastReceiver, filter)

        enableEdgeToEdge()
        setContent {
            CrawlerTheme {
                val navController = rememberNavController()
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = navBackStackEntry?.destination?.route

                val topLevelItems: List<Triple<String, String, ImageVector>> = listOf(
                    Triple(NavigationGraph.ROOT, "任务", Icons.Filled.Home),
                    Triple(NavigationGraph.RESULTS, "结果", Icons.Filled.DateRange),
                    Triple(NavigationGraph.SETTINGS, "设置", Icons.Filled.Settings)
                )

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    bottomBar = {
                        BottomNavigation(
                            backgroundColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.primary
                        ) {
                            topLevelItems.forEach { (route, label, icon) ->
                                val selected = currentRoute == route ||
                                    (route == NavigationGraph.RESULTS && currentRoute?.startsWith(NavigationGraph.RESULTS) == true)
                                BottomNavigationItem(
                                    icon = { Icon(icon, contentDescription = label) },
                                    label = { Text(label) },
                                    selected = selected,
                                    onClick = {
                                        if (!selected) {
                                            navController.navigate(route) {
                                                popUpTo(navController.graph.startDestinationId) {
                                                    saveState = true
                                                }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = navController,
                        startDestination = NavigationGraph.ROOT,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        buildGraph(
                            navController = navController,
                            onTaskClick = { taskId ->
                                navController.navigate("${NavigationGraph.RESULTS}/$taskId")
                            },
                            onNewTask = {
                                navController.navigate("${NavigationGraph.TASK_EDITOR}/new")
                            },
                            onEditTask = { taskId ->
                                navController.navigate("${NavigationGraph.TASK_EDITOR}/$taskId")
                            },
                            onRuleBuilder = { taskId ->
                                navController.navigate("${NavigationGraph.RULE_BUILDER}/$taskId")
                            },
                            onResults = { taskId ->
                                navController.navigate("${NavigationGraph.RESULTS}/$taskId")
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
                }
            }
        }
    }

    override fun onDestroy() {
        LocalBroadcastManager.getInstance(this)
            .unregisterReceiver(crawlBroadcastReceiver)
        super.onDestroy()
    }

    private fun enableEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
    }
}
