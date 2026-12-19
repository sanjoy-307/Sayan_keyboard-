package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.ai.configureAppCheck
import com.example.ui.LipiStudioViewModel
import com.example.ui.screens.AiMultimodalLabScreen
import com.example.ui.screens.CustomizePrivacyScreen
import com.example.ui.screens.RagAgentsScreen
import com.example.ui.screens.StudioSandboxScreen
import com.example.ui.components.UniversalVoiceFloatingHost
import com.example.ui.theme.LipiAITheme

private data class NavTab(
    val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val studioTabs = listOf(
    NavTab(R.string.nav_studio, Icons.Filled.Keyboard, Icons.Outlined.Keyboard, "nav_studio"),
    NavTab(R.string.nav_ai_lab, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "nav_ai_lab"),
    NavTab(R.string.nav_rag_agents, Icons.Filled.Hub, Icons.Outlined.Hub, "nav_rag_agents"),
    NavTab(R.string.nav_customize, Icons.Filled.Tune, Icons.Outlined.Tune, "nav_customize")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            val viewModel: LipiStudioViewModel = viewModel()
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()
            val darkTheme = when (prefs.darkModeOverride) {
                "DARK" -> true
                "LIGHT" -> false
                else -> isSystemInDarkTheme()
            }

            LipiAITheme(darkTheme = darkTheme, dynamicColor = prefs.dynamicColorEnabled) {
                LipiStudioAppShell(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun LipiStudioAppShell(viewModel: LipiStudioViewModel) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        studioTabs.forEachIndexed { idx, tab ->
                            val label = stringResource(tab.titleRes)
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail {
                        studioTabs.forEachIndexed { idx, tab ->
                            val label = stringResource(tab.titleRes)
                            NavigationRailItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier.widthIn(max = 840.dp)
                    when (selectedTab) {
                        0 -> StudioSandboxScreen(viewModel = viewModel, modifier = contentModifier)
                        1 -> AiMultimodalLabScreen(viewModel = viewModel, modifier = contentModifier)
                        2 -> RagAgentsScreen(viewModel = viewModel, modifier = contentModifier)
                        3 -> CustomizePrivacyScreen(viewModel = viewModel, modifier = contentModifier)
                    }
                    UniversalVoiceFloatingHost(
                        viewModel = viewModel,
                        onOpenSettingsTab = { selectedTab = 3 },
                        onOpenCameraOcrTab = { selectedTab = 1 }
                    )
                }
            }
        }
    }
}
