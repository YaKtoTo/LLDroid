package com.lldroid.agent.ui.v4

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lldroid.agent.AgentSession
import com.lldroid.agent.TerminalStore
import com.lldroid.agent.connector.ConnectorApprovalDialog

enum class V4Screen {
    CHAT,
    CHATS,
    SETTINGS,
    API,
    WEBSEARCH,
    MEMORY,
    MCP,
    SKILLS,
    CONNECTOR,
    SHELL,
    APPEARANCE,
    LANGUAGE,
    DOCTOR,
    ABOUT,
    LICENSES,
    TERMINAL,
}

/**
 * Единый стек экранов v4: чат — корень, остальные экраны (чаты, настройки и
 * подэкраны) открываются поверх с общим переходом и Back-навигацией.
 */
@Composable
fun V4App(onEnableAccessibility: () -> Unit) {
    val context = LocalContext.current
    val reduced = LocalV4ReducedMotion.current
    LaunchedEffect(Unit) {
        V4Appearance.init(context)
        AgentSession.init(context)
    }
    // Стек храним как ArrayList<String>, чтобы пережить поворот/пересоздание
    // Activity (rememberSaveable поддерживает ArrayList<String> в Bundle).
    var stackNames by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    val stack = stackNames.mapNotNull { name ->
        runCatching { V4Screen.valueOf(name) }.getOrNull()
    }
    var direction by rememberSaveable { mutableIntStateOf(1) }

    fun push(screen: V4Screen) {
        if (stack.lastOrNull() == screen) return
        direction = 1
        stackNames = ArrayList(stackNames).apply { add(screen.name) }
    }

    fun pop() {
        if (stackNames.isEmpty()) return
        direction = -1
        stackNames = ArrayList(stackNames.dropLast(1))
    }

    fun resetToChat() {
        if (stackNames.isNotEmpty()) {
            direction = -1
            stackNames = ArrayList()
        }
    }

    val terminalRequest = TerminalStore.openRequest
    LaunchedEffect(terminalRequest) {
        if (terminalRequest != null) {
            TerminalStore.selectedId = terminalRequest
            push(V4Screen.TERMINAL)
            TerminalStore.consumeOpenRequest()
        }
    }

    BackHandler(enabled = stack.isNotEmpty()) { pop() }

    val travel = with(LocalDensity.current) { 32.dp.roundToPx() }
    val axis = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val current = stack.lastOrNull() ?: V4Screen.CHAT
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(V4Colors.Page),
    ) {
        AnimatedContent(
            targetState = current,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (reduced) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (initialState == V4Screen.CHAT) {
                    // The sheet is already sliding down. Keep its parent stationary.
                    val enter = slideInVertically(tween(285, easing = V4Ease)) { travel } +
                        fadeIn(tween(190, delayMillis = 65))
                    enter togetherWith fadeOut(tween(155))
                } else if (targetState == V4Screen.CHAT) {
                    val exit = slideOutVertically(tween(210)) { travel } + fadeOut(tween(145))
                    fadeIn(tween(205, delayMillis = 45)) togetherWith exit
                } else {
                    val offset = travel * axis * direction
                    val enter = slideInHorizontally(tween(285, easing = V4Ease)) { offset } +
                        fadeIn(tween(195, delayMillis = 65))
                    val exit = slideOutHorizontally(tween(200, easing = V4Ease)) { -offset / 2 } +
                        fadeOut(tween(125))
                    enter togetherWith exit
                }
            },
            label = "v4ScreenTransition",
        ) { screen ->
            when (screen) {
                V4Screen.CHAT -> V4ChatScreen(
                    onChats = { push(V4Screen.CHATS) },
                    onSettings = { push(V4Screen.SETTINGS) },
                    onMemory = { push(V4Screen.MEMORY) },
                    onMcp = { push(V4Screen.MCP) },
                    onSkills = { push(V4Screen.SKILLS) },
                    onEnableAccessibility = onEnableAccessibility,
                )
                V4Screen.CHATS -> V4ChatsScreen(
                    onBack = { pop() },
                    onOpenedChat = { resetToChat() },
                )
                V4Screen.SETTINGS -> V4SettingsScreen(
                    onBack = { pop() },
                    onOpen = { push(it) },
                    onEnableAccessibility = onEnableAccessibility,
                )
                V4Screen.API -> V4ApiScreen(onBack = { pop() })
                V4Screen.WEBSEARCH -> V4WebSearchScreen(onBack = { pop() })
                V4Screen.MEMORY -> V4MemoryScreen(onBack = { pop() })
                V4Screen.MCP -> V4McpScreen(onBack = { pop() })
                V4Screen.SKILLS -> V4SkillsScreen(onBack = { pop() })
                V4Screen.CONNECTOR -> V4ConnectorScreen(onBack = { pop() })
                V4Screen.SHELL -> V4ShellRightsScreen(onBack = { pop() })
                V4Screen.APPEARANCE -> V4AppearanceScreen(onBack = { pop() })
                V4Screen.LANGUAGE -> V4LanguageScreen(onBack = { pop() })
                V4Screen.DOCTOR -> V4DoctorScreen(
                    onBack = { pop() },
                    onOpen = { push(it) },
                )
                V4Screen.ABOUT -> V4AboutScreen(
                    onBack = { pop() },
                    onLicenses = { push(V4Screen.LICENSES) },
                )
                V4Screen.LICENSES -> V4LicensesScreen(onBack = { pop() })
                V4Screen.TERMINAL -> V4TerminalScreen(onBack = { pop() })
            }
        }
        ConnectorApprovalDialog()
    }

    AgentSession.pendingAsk?.let { ask -> V4AskUserDialog(ask) }
}
