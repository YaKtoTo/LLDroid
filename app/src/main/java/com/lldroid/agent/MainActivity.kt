package com.lldroid.agent

import android.os.Bundle
import android.provider.Settings
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.animation.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.lldroid.agent.ui.theme.LldroidTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
        enableEdgeToEdge()
        setContent {
            LldroidTheme {
                LldroidApp(
                    onEnableAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
            }
        }
    }
}

@Composable
fun LldroidApp(onEnableAccessibility: () -> Unit) {
    var showSettings by remember { mutableStateOf(false) }

    AnimatedContent(
        targetState = showSettings,
        transitionSpec = {
            val enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn()
            val exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut()
            val backEnter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn()
            val backExit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
            if (targetState) {
                (enter togetherWith exit).using(SizeTransform(clip = false))
            } else {
                (backEnter togetherWith backExit).using(SizeTransform(clip = false))
            }
        },
        label = "settingsNav",
    ) { settings ->
        if (settings) {
            SettingsScreen(onBack = { showSettings = false })
        } else {
            MainScreen(
                onSettings = { showSettings = true },
                onEnableAccessibility = onEnableAccessibility,
            )
        }
    }
}

@Composable
fun MainScreen(onSettings: () -> Unit, onEnableAccessibility: () -> Unit) {
    var task by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("LLDroid ready.\nEnable Accessibility Service for full functionality.") }
    var isRunning by remember { mutableStateOf(false) }
    val agentManager = remember { AgentManager() }
    val mode = SettingsManager.visionMode

    Scaffold(
        modifier = Modifier.fillMaxSize(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("LLDroid Agent", style = MaterialTheme.typography.headlineMedium)
                IconButton(
                    onClick = onSettings,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = "Settings",
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    "Vision: ${mode.label}",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            if (!LldroidAccessibilityService.isReady()) {
                Button(onClick = onEnableAccessibility) {
                    Text("Enable Accessibility Service")
                }
            }

            OutlinedTextField(
                value = task,
                onValueChange = { task = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("What should I do?") },
                enabled = !isRunning,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        isRunning = true
                        output = "Running: $task"
                        agentManager.runTask(
                            task = task,
                            onStep = { step -> output += "\n$step" },
                            onResult = { result ->
                                output = result
                                isRunning = false
                            },
                        )
                    },
                    enabled = !isRunning && task.isNotBlank(),
                ) {
                    Text(if (isRunning) "Running..." else "Run")
                }

                if (isRunning) {
                    Button(
                        onClick = {
                            agentManager.stop()
                            output += "\n\nSTOPPED by user"
                            isRunning = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("Stop")
                    }
                }

                OutlinedButton(
                    onClick = { task = ""; output = "Cleared." },
                    enabled = !isRunning,
                ) {
                    Text("Clear")
                }
            }

            HorizontalDivider()

            Text("Output", style = MaterialTheme.typography.titleSmall)

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
            ) {
                SelectionContainer {
                    Text(
                        text = output,
                        modifier = Modifier
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    var selected by remember { mutableStateOf(SettingsManager.visionMode) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            modifier = Modifier.size(28.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Vision Mode",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "How the agent sees the screen. Change if UI elements are not detected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Column(modifier = Modifier.selectableGroup()) {
                VisionMode.entries.forEach { mode ->
                    val status = when (mode) {
                        VisionMode.A11Y -> "Active"
                        VisionMode.SHIZUKU -> "Not configured"
                        VisionMode.ML_KIT -> if (MLKitVisionProvider.isReady) "Ready" else "Initializing..."
                        VisionMode.VISION_LLM -> "Not configured"
                    }
                    if (mode == VisionMode.ML_KIT) {
                        LaunchedEffect(Unit) { MLKitVisionProvider.init() }
                    }
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .selectable(
                                selected = selected == mode,
                                onClick = {
                                    selected = mode
                                    SettingsManager.visionMode = mode
                                },
                                role = Role.RadioButton,
                            ),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected == mode)
                                MaterialTheme.colorScheme.primaryContainer
                            else
                                MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    mode.label,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                RadioButton(
                                    selected = selected == mode,
                                    onClick = null,
                                )
                            }
                            Text(
                                mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            AssistChip(
                                onClick = {},
                                label = { Text(status, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            HorizontalDivider()

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                "About",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "LLDroid Agent v0.1.0\nDeepSeek API · Kotlin+Compose",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
