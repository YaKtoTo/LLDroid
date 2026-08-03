package com.lldroid.agent

import android.os.Bundle
import android.provider.Settings
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LldroidTheme {
                LldroidScreen(
                    onEnableAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
            }
        }
    }
}

@Composable
fun LldroidScreen(onEnableAccessibility: () -> Unit) {
    var task by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("LLDroid ready.\nEnable Accessibility Service for full functionality.") }
    var isRunning by remember { mutableStateOf(false) }
    val agentManager = remember { AgentManager() }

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
            Text("LLDroid Agent", style = MaterialTheme.typography.headlineMedium)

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

@Composable
fun LldroidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(),
        content = content,
    )
}
