package com.crawler.presentation.ui.navigation

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.crawler.presentation.ui.settings.AdbStatusScreen
import com.crawler.presentation.ui.settings.HistoryScreen
import com.crawler.presentation.ui.settings.PermissionStatusScreen
import com.crawler.presentation.ui.settings.SettingsScreen
import com.crawler.presentation.ui.task.ResultsScreen
import com.crawler.presentation.ui.task.RuleBuilderScreen
import com.crawler.presentation.ui.task.TaskEditorScreen
import com.crawler.presentation.ui.task.TaskListScreen
import com.crawler.presentation.viewmodel.TaskViewModel

object NavigationGraph {
    const val ROOT = "tasks"
    const val TASK_EDITOR = "task_editor"
    const val RULE_BUILDER = "rule_builder"
    const val RESULTS = "results"
    const val SETTINGS = "settings"
    const val PERMISSIONS = "permissions"
    const val ADB_STATUS = "adb_status"
    const val HISTORY = "history"
}

fun NavGraphBuilder.buildGraph(
    navController: NavController,
    onTaskClick: (String) -> Unit,
    onNewTask: () -> Unit,
    onEditTask: (String) -> Unit,
    onRuleBuilder: (String) -> Unit,
    onResults: (String) -> Unit,
    onSettings: () -> Unit,
    onPermissions: () -> Unit,
    onAdbStatus: () -> Unit,
    onHistory: () -> Unit
) {
    composable(NavigationGraph.ROOT) {
        TaskListScreen(
            onTaskClick = onTaskClick,
            onNewTask = onNewTask,
            onEditTask = onEditTask,
            onRuleBuilder = onRuleBuilder,
            onResults = onResults
        )
    }
    composable(
        route = "${NavigationGraph.TASK_EDITOR}/{taskId}",
        arguments = listOf(navArgument("taskId") { type = NavType.StringType })
    ) { backStackEntry ->
        val rawTaskId = backStackEntry.arguments?.getString("taskId") ?: ""
        val taskId = if (rawTaskId.isBlank() || rawTaskId == "new") null else rawTaskId
        TaskEditorScreen(
            taskId = taskId,
            onSave = { _ ->
                navController.popBackStack()
            },
            onCancel = { navController.popBackStack() }
        )
    }
    composable(
        route = "${NavigationGraph.RULE_BUILDER}/{taskId}",
        arguments = listOf(navArgument("taskId") { type = NavType.StringType })
    ) { backStackEntry ->
        val taskId = backStackEntry.arguments?.getString("taskId") ?: ""
        RuleBuilderScreen(
            taskId = taskId,
            onBack = { navController.popBackStack() }
        )
    }
    composable(NavigationGraph.RESULTS) {
        val taskViewModel: TaskViewModel = hiltViewModel()
        val tasks by taskViewModel.tasks.collectAsState()
        val latestTaskId = tasks.firstOrNull()?.id ?: ""
        ResultsScreen(
            taskId = latestTaskId,
            onBack = { navController.popBackStack() }
        )
    }
    composable(
        route = "${NavigationGraph.RESULTS}/{taskId}",
        arguments = listOf(navArgument("taskId") { type = NavType.StringType })
    ) { backStackEntry ->
        val taskId = backStackEntry.arguments?.getString("taskId") ?: ""
        ResultsScreen(
            taskId = taskId,
            onBack = { navController.popBackStack() }
        )
    }
    composable(NavigationGraph.SETTINGS) {
        SettingsScreen(
            onBack = { navController.popBackStack() },
            onPermissionsClick = onPermissions,
            onAdbStatusClick = onAdbStatus,
            onHistoryClick = onHistory
        )
    }
    composable(NavigationGraph.PERMISSIONS) {
        PermissionStatusScreen(
            onBack = { navController.popBackStack() }
        )
    }
    composable(NavigationGraph.ADB_STATUS) {
        AdbStatusScreen(
            onBack = { navController.popBackStack() }
        )
    }
    composable(NavigationGraph.HISTORY) {
        HistoryScreen(
            onBack = { navController.popBackStack() }
        )
    }
}
