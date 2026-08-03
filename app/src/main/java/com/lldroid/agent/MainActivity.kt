package com.lldroid.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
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
                LldroidScreen()
            }
        }
    }
}

@Composable
fun LldroidScreen() {
    var task by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("LLDroid ready. Enter a task.") }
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
            Text(
                text = "LLDroid Agent",
                style = MaterialTheme.typography.headlineMedium,
            )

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
                        agentManager.runTask(task) { result ->
                            output = result
                            isRunning = false
                        }
                    },
                    enabled = !isRunning && task.isNotBlank(),
                ) {
                    Text(if (isRunning) "Running..." else "Run")
                }

                OutlinedButton(
                    onClick = {
                        task = ""
                        output = "Cleared."
                    },
                    enabled = !isRunning,
                ) {
                    Text("Clear")
                }
            }

            HorizontalDivider()

            Text(
                text = "Output",
                style = MaterialTheme.typography.titleSmall,
            )

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    text = output,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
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
