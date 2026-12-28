package com.lldroid.agent.ui.v4

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.lldroid.agent.R
import com.lldroid.agent.ActivityBlock
import com.lldroid.agent.AgentManager
import com.lldroid.agent.AgentSession
import com.lldroid.agent.AppText
import com.lldroid.agent.ChatMessage
import com.lldroid.agent.ChatPart
import com.lldroid.agent.ChatRole
import com.lldroid.agent.Haptics
import com.lldroid.agent.MarkdownMessage
import com.lldroid.agent.MessageStatus
import com.lldroid.agent.TerminalStore
import com.lldroid.agent.TextBlock
import com.lldroid.agent.ToolCard
import com.lldroid.agent.activityLabel
import com.lldroid.agent.buildChatBlocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun V4UserMessage(
    msg: ChatMessage,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomEnd = 6.dp,
        bottomStart = 20.dp,
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .padding(start = 24.dp)
                .clip(bubbleShape)
                .background(
                    if (highlighted) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        LocalV4Accent.current.bubbleBg
                    },
                )
                .border(1.dp, Color.White.copy(alpha = 0.06f), bubbleShape)
                .padding(horizontal = 15.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (msg.plainText().isNotBlank()) {
                Text(
                    text = msg.plainText(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = LocalV4Accent.current.bubbleText,
                )
            }
            UserAttachmentGrid(msg.parts.filterIsInstance<ChatPart.AttachmentPart>())
        }
        V4MessageFooter(msg)
    }
}

@Composable
fun V4AgentMessage(
    msg: ChatMessage,
    hideActivity: Boolean = false,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val accent = LocalV4Accent.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (highlighted) {
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.primary.copy(alpha = 0.10f))
                        .padding(6.dp)
                } else {
                    Modifier
                },
            ),
    ) {
        val parts = msg.parts
        if (parts.isEmpty() && msg.streaming) {
            Text(
                text = "▌",
                style = MaterialTheme.typography.bodyLarge,
                color = V4Colors.On,
            )
            return@Column
        }
        val blocks = remember(msg.parts, msg.streaming) { buildChatBlocks(msg) }
        val lastTextBlock = blocks.lastOrNull() as? TextBlock
        val liveActivity = if (msg.streaming) blocks.lastOrNull { it is ActivityBlock } else null
        blocks.forEachIndexed { idx, block ->
            key(block.key) {
                when (block) {
                    is TextBlock -> {
                        val caret = msg.streaming && block === lastTextBlock
                        if (caret) {
                            V4StreamingMarkdown(block.text)
                        } else {
                            MarkdownMessage(text = block.text)
                        }
                    }
                    is ActivityBlock -> {
                        if (!hideActivity) {
                            V4ActivityBlockView(
                                block = block,
                                live = block === liveActivity,
                            )
                        }
                    }
                }
            }
            if (idx != blocks.lastIndex) {
                Spacer(Modifier.height(10.dp))
            }
        }
        val lastPart = msg.parts.lastOrNull()
        if (msg.streaming && lastTextBlock == null && lastPart !is ChatPart.Thinking) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "▌",
                style = MaterialTheme.typography.bodyLarge,
                color = V4Colors.On,
            )
        }
        V4MessageFooter(msg)
    }
}

@Composable
private fun V4StreamingMarkdown(text: String) {
    val latest by rememberUpdatedState(text)
    var rendered by remember { mutableStateOf(text) }
    // Не перерисовываем Markdown на каждый токен: обновляем кадр ~10 раз/с.
    // Длинный стрим показываем простым текстом, финальный Markdown — после завершения.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val interval = if (rendered.length > 8000) 220L else 90L
            kotlinx.coroutines.delay(interval)
            val next = latest
            if (next != rendered) rendered = next
        }
    }
    val caughtUp = rendered.length >= text.length
    val body = if (caughtUp) "$rendered ▌" else rendered
    if (rendered.length > 4000) {
        SelectionContainer {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = V4Colors.On,
            )
        }
    } else {
        MarkdownMessage(text = body)
    }
}

@Composable
fun V4ActivityBlockView(block: ActivityBlock, live: Boolean = false) {
    val accent = LocalV4Accent.current
    val reduced = LocalV4ReducedMotion.current
    var expanded by rememberSaveable(key = "v4cg:${block.key}") { mutableStateOf(false) }
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = v4Tween(200, reduced),
        label = "v4ActivityArrow",
    )
    val meta = remember(block, AppText.language, live) {
        val base = activityLabel(block)
        if (live && block.thoughtCount > 0) {
            "$base · ${AppText.t("думает…")}"
        } else {
            base
        }
    }
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(V4Colors.Surface)
            .border(1.dp, V4Colors.LineSoft, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clickable { expanded = !expanded }
                .padding(start = 14.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            androidx.compose.material3.Icon(
                imageVector = V4Icons.Thoughts,
                contentDescription = null,
                tint = accent.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = AppText.t("Мысли и шаги"),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.5.sp,
                ),
                color = V4Colors.On,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = V4Colors.OnFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 130.dp),
            )
            androidx.compose.material3.Icon(
                imageVector = V4Icons.ChevronDown,
                contentDescription = null,
                tint = V4Colors.OnFaint,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(arrow),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(v4Tween(200, reduced)) + fadeIn(v4Tween(180, reduced)),
            exit = shrinkVertically(v4Tween(160, reduced)) + fadeOut(v4Tween(120, reduced)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(V4Colors.LineSoft),
                )
                Column(
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    block.entries.forEachIndexed { idx, part ->
                        when (part) {
                            is ChatPart.Thinking -> V4ThoughtStep(
                                number = idx + 1,
                                text = part.text,
                                stateKey = "${block.key}:p$idx",
                                live = live && part === block.entries.lastOrNull { it is ChatPart.Thinking && it.text.isNotBlank() },
                            )
                            is ChatPart.Tool -> V4ToolCardView(
                                card = part.card,
                                stateKey = "${block.key}:p$idx",
                            )
                            is ChatPart.AttachmentPart, is ChatPart.Text -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun V4ThoughtStep(
    number: Int,
    text: String,
    stateKey: String,
    live: Boolean,
) {
    val accent = LocalV4Accent.current
    var full by rememberSaveable(key = "v4thought:$stateKey") { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    val visible = if (live && !full && text.length > 1400) {
        "…" + text.takeLast(1400)
    } else {
        text
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.5.sp,
            ),
            color = accent.primary,
            modifier = Modifier.width(14.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            SelectionContainer {
                Text(
                    text = visible,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        fontStyle = FontStyle.Italic,
                    ),
                    color = V4Colors.OnVar,
                    maxLines = if (full) Int.MAX_VALUE else 8,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { overflow = it.hasVisualOverflow },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (overflow || full) {
                Text(
                    text = if (full) AppText.t("Свернуть") else AppText.t("Показать полностью"),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { full = !full }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
fun V4ToolCardView(card: ToolCard, stateKey: String = "") {
    val accent = LocalV4Accent.current
    var expanded by rememberSaveable(key = "v4tc:$stateKey") { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.03f))
            .border(1.dp, V4Colors.LineSoft, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (card.ok) "✓" else "✗",
                color = if (card.ok) accent.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
            Text(
                text = card.title,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = V4Colors.On,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.Icon(
                imageVector = if (expanded) V4Icons.ChevronDown else V4Icons.ChevronRight,
                contentDescription = null,
                tint = V4Colors.OnFaint,
                modifier = Modifier.size(14.dp),
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = card.detail,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                        ),
                        color = V4Colors.OnVar,
                        softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                }
                val terminalId = card.terminalId
                if (terminalId != null) {
                    Text(
                        text = AppText.t("Открыть терминал"),
                        style = MaterialTheme.typography.labelMedium,
                        color = accent.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { TerminalStore.requestOpen(terminalId) }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun V4MessageFooter(msg: ChatMessage) {
    if (msg.streaming) return
    val status = when (msg.status) {
        MessageStatus.ERROR -> AppText.t("Ошибка")
        MessageStatus.STOPPED -> AppText.t("Остановлено")
        MessageStatus.INCOMPLETE -> AppText.t("Не подтверждено")
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp, max = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val time = if (msg.createdAt > 0L) v4ClockTime(msg.createdAt) else ""
        val meta = buildList {
            if (time.isNotBlank()) add(time)
            if (msg.role == ChatRole.AGENT && msg.model.isNotBlank()) add(msg.model)
        }.joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = V4Colors.OnFaint,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 2.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (status != null) {
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = when (msg.status) {
                    MessageStatus.ERROR -> MaterialTheme.colorScheme.error
                    MessageStatus.INCOMPLETE -> LocalV4Accent.current.primary
                    else -> V4Colors.OnVar
                },
            )
        }
        if (msg.plainText().isNotBlank() && msg.id != 0L) {
            V4MessageActions(msg)
        }
    }
}

@Composable
private fun V4MessageActions(msg: ChatMessage) {
    var expanded by remember { mutableStateOf(false) }
    var editOpen by remember { mutableStateOf(false) }
    var editText by remember(msg.id) { mutableStateOf(msg.plainText()) }
    var deleteOpen by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val view = LocalView.current
    val agentManager = remember(ctx) { AgentManager(ctx) }
    val isRunning = AgentSession.isRunning
    val isUser = msg.role == ChatRole.USER && msg.id != 0L
    val isLastAgent = msg.role == ChatRole.AGENT && msg.id != 0L &&
        AgentSession.messages.lastOrNull { it.role == ChatRole.AGENT }?.id == msg.id
    Box {
        V4IconButton(
            icon = V4Icons.Dots,
            contentDescription = AppText.t("Действия с сообщением"),
            onClick = { expanded = true },
            tint = V4Colors.OnFaint,
            size = 32.dp,
            iconSize = 18.dp,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(AppText.t("Копировать")) },
                onClick = {
                    expanded = false
                    v4CopyMessage(ctx, msg)
                    Haptics.tick(view)
                },
            )
            DropdownMenuItem(
                text = { Text(AppText.t("Поделиться")) },
                onClick = {
                    expanded = false
                    v4SharePlainText(
                        ctx,
                        AppText.t("Сообщение"),
                        com.lldroid.agent.ChatExport.singleMessageText(msg),
                    )
                },
            )
            if (isLastAgent) {
                DropdownMenuItem(
                    text = { Text(AppText.t("Повторить")) },
                    onClick = {
                        expanded = false
                        Haptics.tick(view)
                        agentManager.retry(msg.id)
                    },
                )
            }
            if (isUser && !isRunning) {
                DropdownMenuItem(
                    text = { Text(AppText.t("Изменить и отправить")) },
                    onClick = {
                        expanded = false
                        editText = msg.plainText()
                        editOpen = true
                    },
                )
            }
            if (!isRunning) {
                DropdownMenuItem(
                    text = {
                        Text(
                            AppText.t("Удалить"),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        expanded = false
                        deleteOpen = true
                    },
                )
            }
        }
    }
    if (editOpen) {
        AlertDialog(
            onDismissRequest = { editOpen = false },
            title = { Text(AppText.t("Изменить и отправить")) },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 8,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val text = editText.trim()
                        if (text.isNotEmpty()) {
                            editOpen = false
                            agentManager.editAndResend(msg.id, text)
                        }
                    },
                    enabled = editText.isNotBlank(),
                ) {
                    Text(AppText.t("Отправить"))
                }
            },
            dismissButton = {
                TextButton(onClick = { editOpen = false }) {
                    Text(AppText.t("Отмена"))
                }
            },
        )
    }
    if (deleteOpen) {
        V4ConfirmDialog(
            title = AppText.t("Удалить сообщение?"),
            text = AppText.t("Сообщение будет удалено из текущего чата."),
            confirmText = AppText.t("Удалить"),
            onConfirm = {
                deleteOpen = false
                agentManager.deleteMessage(msg.id)
            },
            onDismiss = { deleteOpen = false },
            dangerous = true,
        )
    }
}

@Composable
fun V4PendingAttachmentsRow(
    attachments: List<com.lldroid.agent.Attachment>,
    onRemove: (com.lldroid.agent.Attachment) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attachments.forEach { attachment ->
            V4AttachmentTile(
                attachment = attachment,
                modifier = Modifier.size(64.dp),
                onRemove = { onRemove(attachment) },
            )
        }
    }
}

@Composable
private fun V4AttachmentTile(
    attachment: com.lldroid.agent.Attachment,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val isImage = attachment.mime.startsWith("image/")
    val bitmap by produceState<android.graphics.Bitmap?>(
        initialValue = null,
        key1 = attachment.path,
        key2 = isImage,
    ) {
        value = if (isImage) {
            withContext(Dispatchers.IO) { v4DecodeAttachment(attachment.path, 512) }
        } else {
            null
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
    ) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = attachment.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(6.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                androidx.compose.material3.Icon(
                    painter = painterResource(R.drawable.ic_attach),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    attachment.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    imageVector = V4Icons.Close,
                    contentDescription = AppText.t("Убрать"),
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun UserAttachmentGrid(parts: List<ChatPart.AttachmentPart>) {
    if (parts.isEmpty()) return
    val attachments = parts.map { it.attachment }
    val images = attachments.filter { it.mime.startsWith("image/") }
    val files = attachments.filterNot { it.mime.startsWith("image/") }
    var preview by remember { mutableStateOf<com.lldroid.agent.Attachment?>(null) }

    if (images.size == 1) {
        val bitmap by produceState<android.graphics.Bitmap?>(
            initialValue = null,
            key1 = images[0].path,
        ) {
            value = withContext(Dispatchers.IO) {
                v4DecodeAttachment(images[0].path, 1024)
            }
        }
        val loadedSingle = bitmap
        val ratio = if (loadedSingle != null && loadedSingle.height > 0) {
            (loadedSingle.width.toFloat() / loadedSingle.height).coerceIn(0.7f, 1.8f)
        } else {
            4f / 3f
        }
        V4AttachmentTile(
            attachment = images[0],
            modifier = Modifier
                .width(220.dp)
                .aspectRatio(ratio),
            onClick = { preview = images[0] },
        )
    } else if (images.size > 1) {
        images.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { attachment ->
                    V4AttachmentTile(
                        attachment = attachment,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                        onClick = { preview = attachment },
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    files.forEach { attachment ->
        val shape = RoundedCornerShape(12.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Color.Black.copy(alpha = 0.18f))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.material3.Icon(
                painter = painterResource(R.drawable.ic_attach),
                contentDescription = null,
                tint = LocalV4Accent.current.bubbleText,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    attachment.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalV4Accent.current.bubbleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    v4FormatBytes(attachment.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalV4Accent.current.bubbleText.copy(alpha = 0.7f),
                )
            }
        }
    }

    preview?.let { attachment ->
        AttachmentPreviewDialog(attachment) { preview = null }
    }
}

@Composable
private fun AttachmentPreviewDialog(attachment: com.lldroid.agent.Attachment, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                val bitmap by produceState<android.graphics.Bitmap?>(
                    initialValue = null,
                    key1 = attachment.path,
                ) {
                    value = withContext(Dispatchers.IO) {
                        v4DecodeAttachment(attachment.path, 2048)
                    }
                }
                val loaded = bitmap
                if (loaded != null) {
                    Image(
                        bitmap = loaded.asImageBitmap(),
                        contentDescription = attachment.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        attachment.name,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .padding(12.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    imageVector = V4Icons.Close,
                    contentDescription = AppText.t("Закрыть"),
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
fun V4AskUserDialog(ask: AgentSession.AskRequest) {
    var value by remember(ask.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { AgentSession.cancelAsk() },
        title = { Text(AppText.t("Вопрос от агента")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.question)
                ask.options.forEach { option ->
                    Text(
                        text = option,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = LocalV4Accent.current.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.045f))
                            .clickable { AgentSession.answerAsk(option) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                V4Field(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = AppText.t("Ответ"),
                    password = ask.secret,
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { AgentSession.answerAsk(value) },
                enabled = value.isNotBlank(),
            ) {
                Text(AppText.t("Отправить"))
            }
        },
        dismissButton = {
            TextButton(onClick = { AgentSession.cancelAsk() }) {
                Text(AppText.t("Отмена"))
            }
        },
    )
}
