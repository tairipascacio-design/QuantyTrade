package com.example

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.screens.ConfigScreen
import com.example.ui.screens.EnginesScreen
import com.example.ui.screens.ExecutionScreen
import com.example.ui.screens.OrchestratorScreen
import com.example.ui.theme.ApexFlowTheme
import com.example.ui.theme.EmpireGoldBright
import com.example.ui.theme.EmpireGoldDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.TextMuted
import com.example.viewmodel.TradingViewModel
import com.example.worker.TradingUiState

private enum class TerminalRoute(
    val route: String,
    val labelRes: Int,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector
) {
    ORCHESTRATOR("orchestrator", R.string.nav_orchestrator, Icons.Filled.AccountBalance, Icons.Outlined.AccountBalance),
    ENGINES("engines", R.string.nav_engines, Icons.Filled.Layers, Icons.Outlined.Layers),
    EXECUTION("execution", R.string.nav_execution, Icons.Filled.Bolt, Icons.Outlined.Bolt),
    CONFIG("config", R.string.nav_config, Icons.Filled.VpnKey, Icons.Outlined.VpnKey)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            ApexFlowTheme {
                ApexFlowApp()
            }
        }
    }
}

@Composable
fun ApexFlowApp(viewModel: TradingViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tradeHistory by viewModel.tradeHistory.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()

    // Native Keep-Awake active while engine is ARMED so the Hyperliquid L1 loop & Trailing Stop stay live
    val context = LocalContext.current
    val isArmed = uiState.config.autoExecute && !uiState.config.killSwitchActive
    DisposableEffect(isArmed) {
        val window = (context as? Activity)?.window
        if (isArmed) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        val useNavRail = maxWidth >= 640.dp

        if (useNavRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = ObsidianSurface,
                    modifier = Modifier.statusBarsPadding()
                ) {
                    TerminalRoute.entries.forEach { dest ->
                        val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                        val label = stringResource(dest.labelRes)
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateTo(dest.route) },
                            icon = {
                                Icon(
                                    imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                    contentDescription = label
                                )
                            },
                            label = { Text(label) },
                            modifier = Modifier.testTag("nav_${dest.route}"),
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = EmpireGoldBright,
                                selectedTextColor = EmpireGoldBright,
                                indicatorColor = EmpireGoldDim,
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted
                            )
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    TerminalNavHost(
                        navController = navController,
                        uiState = uiState,
                        tradeHistory = tradeHistory,
                        auditLogs = auditLogs,
                        viewModel = viewModel
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = ObsidianBg,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    NavigationBar(
                        containerColor = ObsidianSurface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        TerminalRoute.entries.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            val label = stringResource(dest.labelRes)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.activeIcon else dest.inactiveIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_${dest.route}"),
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = EmpireGoldBright,
                                    selectedTextColor = EmpireGoldBright,
                                    indicatorColor = EmpireGoldDim,
                                    unselectedIconColor = TextMuted,
                                    unselectedTextColor = TextMuted
                                )
                            )
                        }
                    }
                }
            ) { innerPadding ->
                TerminalNavHost(
                    navController = navController,
                    uiState = uiState,
                    tradeHistory = tradeHistory,
                    auditLogs = auditLogs,
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}

@Composable
private fun TerminalNavHost(
    navController: androidx.navigation.NavHostController,
    uiState: TradingUiState,
    tradeHistory: List<com.example.data.local.TradeRecordEntity>,
    auditLogs: List<com.example.data.local.EngineLogEntity>,
    viewModel: TradingViewModel,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController = navController,
        startDestination = TerminalRoute.ORCHESTRATOR.route,
        modifier = modifier
    ) {
        composable(TerminalRoute.ORCHESTRATOR.route) {
            OrchestratorScreen(
                state = uiState,
                onSelectSymbol = viewModel::selectSymbol,
                onFocusCoin = viewModel::focusCoin,
                onToggleAutoExecute = viewModel::toggleAutoExecute,
                onTriggerKillSwitch = viewModel::triggerKillSwitch,
                onResetCircuitBreaker = viewModel::resetCircuitBreaker
            )
        }
        composable(TerminalRoute.ENGINES.route) {
            EnginesScreen(state = uiState)
        }
        composable(TerminalRoute.EXECUTION.route) {
            ExecutionScreen(
                state = uiState,
                tradeHistory = tradeHistory,
                auditLogs = auditLogs,
                onClosePosition = viewModel::closePosition,
                onFlattenAll = viewModel::flattenAll,
                onRunOrphanClean = viewModel::runOrphanCleanNow,
                onDispatchTactical = viewModel::dispatchTacticalOrder,
                onClearHistory = viewModel::clearTradeHistory
            )
        }
        composable(TerminalRoute.CONFIG.route) {
            ConfigScreen(
                config = uiState.config,
                walletStatus = uiState.walletStatus,
                circuitBreaker = uiState.circuitBreaker,
                onSetMainnet = viewModel::setMainnet,
                onUpdateConfig = viewModel::updateConfig,
                onResetCircuitBreaker = viewModel::resetCircuitBreaker,
                onResetDefaults = viewModel::resetConfigDefaults
            )
        }
    }
}
