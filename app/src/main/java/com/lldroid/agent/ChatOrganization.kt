package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Автор сообщения в нейтральной модели поиска (не зависит от Compose). */
enum class ChatAuthor {
    USER,
    AGENT,
}

/**
 * Нейтральное представление сообщения для поиска.
 * Собирается из [ChatMessage] адаптером [ChatOrganization.fromConversation]
 * либо из JSON [ConversationStore].
 */
data class ChatSearchMessage(
    val id: Long,
    val author: ChatAuthor,
    val text: String = "",
    val thinking: String = "",
    val createdAt: Long = 0L,
    val model: String = "",
    val attachments: List<String> = emptyList(),
) {
    /** Текст, по которому реально идёт поиск (text + имена вложений + опционально thinking). */
    fun searchableText(includeThinking: Boolean): String {
        val sb = StringBuilder()
        if (text.isNotBlank()) sb.append(text)
        for (name in attachments) {
            if (name.isBlank()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(name)
        }
        if (includeThinking && thinking.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(thinking)
        }
        return sb.toString()
    }
}

/** Нейтральное представление чата для организации/поиска. */
data class ChatDocument(
    val id: String,
    val title: String,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val messages: List<ChatSearchMessage> = emptyList(),
)

/** Папка чатов. [colorArgb] — необязательный цвет 0xRRGGBB/0xAARRGGBB. */
data class ChatFolder(
    val id: String,
    val name: String,
    val colorArgb: Long? = null,
    val createdAt: Long = 0L,
)

/** Метаданные конкретного чата: pin / archive / папка. */
data class ChatMetadata(
    val chatId: String,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val folderId: String? = null,
) {
    val isDefault: Boolean
        get() = !pinned && !archived && folderId == null
}

/** Сериализуемое состояние организации чатов. */
data class ChatOrgState(
    val folders: List<ChatFolder> = emptyList(),
    val chats: Map<String, ChatMetadata> = emptyMap(),
) {
    fun metadata(chatId: String): ChatMetadata = chats[chatId] ?: ChatMetadata(chatId)

    fun isPinned(chatId: String): Boolean = metadata(chatId).pinned

    fun isArchived(chatId: String): Boolean = metadata(chatId).archived

    fun folderOf(chatId: String): String? = metadata(chatId).folderId
}

enum class ChatOrgErrorCode {
    INVALID_FOLDER_ID,
    INVALID_FOLDER_NAME,
    DUPLICATE_FOLDER_ID,
    DUPLICATE_FOLDER_NAME,
    FOLDER_LIMIT_REACHED,
    FOLDER_NOT_FOUND,
    INVALID_FOLDER_COLOR,
    INVALID_CHAT_ID,
    INVALID_QUERY,
    INVALID_LIMIT,
    INVALID_OFFSET,
    INVALID_SNIPPET_RADIUS,
    INVALID_MESSAGE_LIMIT,
    INVALID_DATE_RANGE,
    INVALID_STATE,
    INVALID_JSON,
    UNSUPPORTED_VERSION,
}

data class ChatOrgError(
    val code: ChatOrgErrorCode,
    val message: String,
    val field: String? = null,
)

/** Структурированный результат операций: Success(value) либо Failure(error). */
sealed class ChatOrgResult<out T> {
    data class Success<out T>(val value: T) : ChatOrgResult<T>()
    data class Failure(val error: ChatOrgError) : ChatOrgResult<Nothing>()

    val isSuccess: Boolean get() = this is Success
    val isFailure: Boolean get() = this is Failure

    fun getOrNull(): T? = (this as? Success)?.value
    fun errorOrNull(): ChatOrgError? = (this as? Failure)?.error

    inline fun map(transform: (T) -> R): ChatOrgResult<R> = when (this) {
        is Success -> Success(transform(value))
        is Failure -> this
    }

    inline fun flatMap(transform: (T) -> ChatOrgResult<R>): ChatOrgResult<R> = when (this) {
        is Success -> transform(value)
        is Failure -> this
    }
}

sealed interface ChatFolderFilter {
    object All : ChatFolderFilter
    object Uncategorized : ChatFolderFilter
    data class Folder(val folderId: String) : ChatFolderFilter
}

enum class ArchiveFilter {
    EXCLUDE,
    INCLUDE,
    ONLY,
}

enum class PinnedFilter {
    ALL,
    PINNED_ONLY,
    UNPINNED_ONLY,
}

enum class ChatSortOrder {
    RELEVANCE,
    UPDATED_DESC,
    UPDATED_ASC,
    TITLE_ASC,
    TITLE_DESC,
}

data class ChatFilter(
    val folder: ChatFolderFilter = ChatFolderFilter.All,
    val archive: ArchiveFilter = ArchiveFilter.EXCLUDE,
    val pinned: PinnedFilter = PinnedFilter.ALL,
    val roles: Set<ChatAuthor> = emptySet(),
    val updatedAfter: Long? = null,
    val updatedBefore: Long? = null,
    val includeThinking: Boolean = false,
)

data class ChatSearchQuery(
    val text: String = "",
    val filter: ChatFilter = ChatFilter(),
    val sort: ChatSortOrder = ChatSortOrder.RELEVANCE,
    val limit: Int = ChatOrganization.DEFAULT_SEARCH_LIMIT,
    val offset: Int = 0,
    val snippetRadius: Int = ChatOrganization.DEFAULT_SNIPPET_RADIUS,
    val maxMessageHitsPerChat: Int = ChatOrganization.DEFAULT_MAX_MESSAGE_HITS,
)

/** Диапазон подсветки [start, end) в строке сниппета/заголовка. */
data class ChatHighlight(val start: Int, val end: Int)

data class ChatSnippet(
    val text: String,
    val highlights: List<ChatHighlight>,
)

data class ChatMessageHit(
    val messageId: Long,
    val author: ChatAuthor,
    val createdAt: Long,
    val snippet: ChatSnippet,
    val matchedTerms: Int,
)

data class ChatSearchHit(
    val chatId: String,
    val title: String,
    val updatedAt: Long,
    val pinned: Boolean,
    val archived: Boolean,
    val folderId: String?,
    val titleMatch: Boolean,
    val titleHighlights: List<ChatHighlight>,
    val messageHits: List<ChatMessageHit>,
    val totalMessageMatches: Int,
    val score: Int,
)

data class ChatSearchResponse(
    val query: ChatSearchQuery,
    val hits: List<ChatSearchHit>,
    val totalHits: Int,
    val hasMore: Boolean,
)

/**
 * Pure-Kotlin модуль организации чатов: поиск, фильтры, сниппеты,
 * папки, pin/archive и JSON-сериализация метаданных.
 *
 * Ничего не знает о файловой системе/Android: принимает [ChatDocument]
 * и [ChatOrgState], возвращает новые иммутабельные значения и
 * структурированные ошибки [ChatOrgResult].
 */
object ChatOrganization {
    const val STATE_VERSION = 1
    const val MAX_FOLDER_NAME_LENGTH = 40
    const val MAX_FOLDERS = 100
    const val MAX_QUERY_LENGTH = 200
    const val DEFAULT_SEARCH_LIMIT = 20
    const val MAX_SEARCH_LIMIT = 100
    const val DEFAULT_SNIPPET_RADIUS = 60
    const val MIN_SNIPPET_RADIUS = 10
    const val MAX_SNIPPET_RADIUS = 300
    const val DEFAULT_MAX_MESSAGE_HITS = 5
    const val MAX_MESSAGE_HITS = 20

    private val FOLDER_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val CHAT_ID_REGEX = Regex("^[A-Za-z0-9._:-]{1,128}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val MAX_COLOR = 0xFFFFFFFFL

    // ---------------------------------------------------------------------
    // Адаптеры к ChatModels / ConversationStore (без правки этих файлов)
    // ---------------------------------------------------------------------

    /** Конвертирует [Conversation] в нейтральный [ChatDocument]. */
    fun fromConversation(conversation: Conversation): ChatDocument = ChatDocument(
        id = conversation.id,
        title = conversation.title,
        createdAt = conversation.createdAt,
        updatedAt = conversation.updatedAt,
        messages = conversation.messages.map { msg ->
            val texts = msg.parts.filterIsInstance<ChatPart.Text>()
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
            val thinking = msg.parts.filterIsInstance<ChatPart.Thinking>()
                .map { it.text.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            val attachments = msg.parts.filterIsInstance<ChatPart.AttachmentPart>()
                .map { it.attachment.name.trim() }
                .filter { it.isNotEmpty() }
            ChatSearchMessage(
                id = msg.id,
                author = if (msg.role == ChatRole.USER) ChatAuthor.USER else ChatAuthor.AGENT,
                text = texts.joinToString("\n"),
                thinking = thinking,
                createdAt = msg.createdAt,
                model = msg.model,
                attachments = attachments,
            )
        },
    )

    fun fromConversations(conversations: List<Conversation>): List<ChatDocument> =
        conversations.map { fromConversation(it) }

    /** Чат только с заголовком/временем (без сообщений) из элемента списка ConversationStore. */
    fun fromConvMeta(meta: ConvMeta): ChatDocument = ChatDocument(
        id = meta.id,
        title = meta.title,
        createdAt = 0L,
        updatedAt = meta.updatedAt,
        messages = emptyList(),
    )

    /** Разбирает JSON одного чата в формате [ConversationStore]. */
    fun fromConversationJson(json: String): ChatOrgResult<ChatDocument> = try {
        if (json.isBlank()) parseFail(ChatOrgErrorCode.INVALID_JSON, "Conversation JSON is empty")
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Malformed conversation JSON: ${e.message}")
        }
        ChatOrgResult.Success(parseConversationObject(root))
    } catch (e: OrgParseException) {
        ChatOrgResult.Failure(e.error)
    } catch (e: Exception) {
        ChatOrgResult.Failure(
            ChatOrgError(ChatOrgErrorCode.INVALID_JSON, "Malformed conversation JSON: ${e.message}"),
        )
    }

    /**
     * Разбирает JSON-массив чатов либо объект {"conversations": [...]}
     * (формат данных для импорта/тестов интеграции).
     */
    fun fromConversationsJson(json: String): ChatOrgResult<List<ChatDocument>> = try {
        if (json.isBlank()) parseFail(ChatOrgErrorCode.INVALID_JSON, "Conversations JSON is empty")
        val trimmed = json.trim()
        val array: JSONArray = if (trimmed.startsWith("[")) {
            try {
                JSONArray(trimmed)
            } catch (e: JSONException) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Malformed conversations JSON: ${e.message}")
            }
        } else {
            val root = try {
                JSONObject(trimmed)
            } catch (e: JSONException) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Malformed conversations JSON: ${e.message}")
            }
            val value = root.opt("conversations")
            if (value !is JSONArray) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Field 'conversations' must be an array", "conversations")
            }
            value
        }
        val docs = mutableListOf<ChatDocument>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            if (item !is JSONObject) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "conversations[$i] must be an object", "conversations[$i]")
            }
            docs.add(parseConversationObject(item))
        }
        ChatOrgResult.Success(docs)
    } catch (e: OrgParseException) {
        ChatOrgResult.Failure(e.error)
    } catch (e: Exception) {
        ChatOrgResult.Failure(
            ChatOrgError(ChatOrgErrorCode.INVALID_JSON, "Malformed conversations JSON: ${e.message}"),
        )
    }

    // ---------------------------------------------------------------------
    // Поиск / фильтры / сортировка / лимиты
    // ---------------------------------------------------------------------

    fun tokenizeQuery(raw: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (part in raw.trim().split(WHITESPACE_REGEX)) {
            if (part.isNotEmpty()) seen.add(part.lowercase(Locale.ROOT))
        }
        return seen.toList()
    }

    /**
     * Ищет чаты и сообщения. Пустой [ChatSearchQuery.text] работает как
     * просмотр списка чатов с фильтрами/сортировкой (без messageHits).
     *
     * Условие по токенам: все слова запроса (AND) должны встречаться
     * в заголовке чата или в одном сообщении (без учёта регистра).
     */
    fun search(
        documents: List<ChatDocument>,
        state: ChatOrgState = ChatOrgState(),
        query: ChatSearchQuery = ChatSearchQuery(),
    ): ChatOrgResult<ChatSearchResponse> {
        validateQuery(query).let { result ->
            if (result is ChatOrgResult.Failure) return result
        }
        val folderFilter = query.filter.folder
        if (folderFilter is ChatFolderFilter.Folder) {
            val folderId = folderFilter.folderId
            if (!FOLDER_ID_REGEX.matches(folderId)) {
                return failure(
                    ChatOrgErrorCode.INVALID_FOLDER_ID,
                    "Invalid folder id '$folderId'",
                    "folder.folderId",
                )
            }
            if (state.folders.none { it.id == folderId }) {
                return failure(
                    ChatOrgErrorCode.FOLDER_NOT_FOUND,
                    "Folder '$folderId' not found",
                    "folder.folderId",
                )
            }
        }
        val tokens = tokenizeQuery(query.text)
        val hits = documents.mapNotNull { doc -> evaluateDocument(doc, state, query, tokens) }
        val sorted = hits.sortedWith(comparatorFor(query.sort))
        val total = sorted.size
        val from = query.offset.coerceAtMost(total)
        val to = (from + query.limit).coerceAtMost(total)
        val page = if (from < to) sorted.subList(from, to).toList() else emptyList()
        return ChatOrgResult.Success(
            ChatSearchResponse(
                query = query,
                hits = page,
                totalHits = total,
                hasMore = to < total,
            ),
        )
    }

    private fun validateQuery(query: ChatSearchQuery): ChatOrgResult<Unit> {
        if (query.text.length > MAX_QUERY_LENGTH) {
            return failure(
                ChatOrgErrorCode.INVALID_QUERY,
                "Query is too long (max $MAX_QUERY_LENGTH characters)",
                "text",
            )
        }
        if (query.limit !in 1..MAX_SEARCH_LIMIT) {
            return failure(
                ChatOrgErrorCode.INVALID_LIMIT,
                "Limit must be in 1..$MAX_SEARCH_LIMIT",
                "limit",
            )
        }
        if (query.offset < 0) {
            return failure(ChatOrgErrorCode.INVALID_OFFSET, "Offset must be >= 0", "offset")
        }
        if (query.snippetRadius !in MIN_SNIPPET_RADIUS..MAX_SNIPPET_RADIUS) {
            return failure(
                ChatOrgErrorCode.INVALID_SNIPPET_RADIUS,
                "Snippet radius must be in $MIN_SNIPPET_RADIUS..$MAX_SNIPPET_RADIUS",
                "snippetRadius",
            )
        }
        if (query.maxMessageHitsPerChat !in 1..MAX_MESSAGE_HITS) {
            return failure(
                ChatOrgErrorCode.INVALID_MESSAGE_LIMIT,
                "maxMessageHitsPerChat must be in 1..$MAX_MESSAGE_HITS",
                "maxMessageHitsPerChat",
            )
        }
        val after = query.filter.updatedAfter
        val before = query.filter.updatedBefore
        if (after != null && before != null && after > before) {
            return failure(
                ChatOrgErrorCode.INVALID_DATE_RANGE,
                "updatedAfter must be <= updatedBefore",
                "filter",
            )
        }
        return ChatOrgResult.Success(Unit)
    }

    private fun evaluateDocument(
        doc: ChatDocument,
        state: ChatOrgState,
        query: ChatSearchQuery,
        tokens: List<String>,
    ): ChatSearchHit? {
        val meta = state.metadata(doc.id)
        if (!matchesFilters(doc, meta, query.filter)) return null
        if (tokens.isEmpty()) {
            return ChatSearchHit(
                chatId = doc.id,
                title = doc.title,
                updatedAt = doc.updatedAt,
                pinned = meta.pinned,
                archived = meta.archived,
                folderId = meta.folderId,
                titleMatch = false,
                titleHighlights = emptyList(),
                messageHits = emptyList(),
                totalMessageMatches = 0,
                score = 0,
            )
        }
        val titleLower = doc.title.lowercase(Locale.ROOT)
        val titleTokens = tokens.count { titleLower.contains(it) }
        val titleMatch = titleTokens == tokens.size
        val titleHighlights = if (titleMatch) highlightsIn(doc.title, tokens) else emptyList()
        val messageHits = mutableListOf<ChatMessageHit>()
        var totalMatches = 0
        var termOccurrences = 0
        for (msg in doc.messages) {
            if (query.filter.roles.isNotEmpty() && msg.author !in query.filter.roles) continue
            val text = msg.searchableText(query.filter.includeThinking)
            if (text.isBlank()) continue
            val lower = text.lowercase(Locale.ROOT)
            if (!tokens.all { lower.contains(it) }) continue
            totalMatches++
            if (messageHits.size < query.maxMessageHitsPerChat) {
                val snippet = buildSnippet(text, tokens, query.snippetRadius) ?: continue
                val matchedTerms = tokens.count { lower.contains(it) }
                termOccurrences += matchedTerms
                messageHits.add(
                    ChatMessageHit(
                        messageId = msg.id,
                        author = msg.author,
                        createdAt = msg.createdAt,
                        snippet = snippet,
                        matchedTerms = matchedTerms,
                    ),
                )
            }
        }
        if (!titleMatch && totalMatches == 0) return null
        val score = (if (titleMatch) 100 else 0) +
            titleTokens * 5 +
            totalMatches * 20 +
            termOccurrences
        return ChatSearchHit(
            chatId = doc.id,
            title = doc.title,
            updatedAt = doc.updatedAt,
            pinned = meta.pinned,
            archived = meta.archived,
            folderId = meta.folderId,
            titleMatch = titleMatch,
            titleHighlights = titleHighlights,
            messageHits = messageHits,
            totalMessageMatches = totalMatches,
            score = score,
        )
    }

    private fun matchesFilters(doc: ChatDocument, meta: ChatMetadata, filter: ChatFilter): Boolean {
        val folderOk = when (val folder = filter.folder) {
            is ChatFolderFilter.All -> true
            is ChatFolderFilter.Uncategorized -> meta.folderId == null
            is ChatFolderFilter.Folder -> meta.folderId == folder.folderId
        }
        if (!folderOk) return false
        val archiveOk = when (filter.archive) {
            ArchiveFilter.EXCLUDE -> !meta.archived
            ArchiveFilter.INCLUDE -> true
            ArchiveFilter.ONLY -> meta.archived
        }
        if (!archiveOk) return false
        val pinnedOk = when (filter.pinned) {
            PinnedFilter.ALL -> true
            PinnedFilter.PINNED_ONLY -> meta.pinned
            PinnedFilter.UNPINNED_ONLY -> !meta.pinned
        }
        if (!pinnedOk) return false
        val after = filter.updatedAfter
        if (after != null && doc.updatedAt < after) return false
        val before = filter.updatedBefore
        if (before != null && doc.updatedAt > before) return false
        return true
    }

    private fun comparatorFor(sort: ChatSortOrder): Comparator<ChatSearchHit> {
        val pinnedFirst = compareByDescending<ChatSearchHit> { it.pinned }
        return when (sort) {
            ChatSortOrder.RELEVANCE -> pinnedFirst
                .thenByDescending { it.score }
                .thenByDescending { it.updatedAt }
                .thenBy { it.chatId }
            ChatSortOrder.UPDATED_DESC -> pinnedFirst
                .thenByDescending { it.updatedAt }
                .thenBy { it.chatId }
            ChatSortOrder.UPDATED_ASC -> pinnedFirst
                .thenBy { it.updatedAt }
                .thenBy { it.chatId }
            ChatSortOrder.TITLE_ASC -> pinnedFirst
                .thenComparator { a, b -> compareTitles(a.title, b.title) }
                .thenByDescending { it.updatedAt }
                .thenBy { it.chatId }
            ChatSortOrder.TITLE_DESC -> pinnedFirst
                .thenComparator { a, b -> compareTitles(b.title, a.title) }
                .thenByDescending { it.updatedAt }
                .thenBy { it.chatId }
        }
    }

    private fun compareTitles(a: String, b: String): Int =
        a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT))

    /** Строит сниппет вокруг первого вхождения любого токена с подсветкой всех токенов. */
    fun buildSnippet(text: String, tokens: List<String>, radius: Int): ChatSnippet? {
        val cleanTokens = tokens.map { it.lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        if (text.isEmpty() || cleanTokens.isEmpty()) return null
        val lower = text.lowercase(Locale.ROOT)
        if (lower.length != text.length) {
            // Экзотическая локализация меняет длину строки — ищем по исходному тексту без регистра.
            return buildSnippetFallback(text, cleanTokens, radius)
        }
        var earliest = -1
        var earliestLen = 0
        for (token in cleanTokens) {
            val idx = lower.indexOf(token)
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx
                earliestLen = token.length
            }
        }
        if (earliest < 0) return null
        val start = maxOf(0, earliest - radius)
        val end = minOf(text.length, earliest + maxOf(earliestLen, 1) + radius)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        val raw = text.substring(start, end)
        val sanitized = sanitizeSnippet(raw)
        val body = prefix + sanitized + suffix
        val highlights = highlightsIn(sanitized, cleanTokens).map {
            ChatHighlight(prefix.length + it.start, prefix.length + it.end)
        }
        return ChatSnippet(body, highlights)
    }

    private fun buildSnippetFallback(text: String, tokens: List<String>, radius: Int): ChatSnippet? {
        var earliest = -1
        var earliestLen = 0
        for (token in tokens) {
            val idx = indexOfIgnoreCase(text, token)
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx
                earliestLen = token.length
            }
        }
        if (earliest < 0) return null
        val start = maxOf(0, earliest - radius)
        val end = minOf(text.length, earliest + maxOf(earliestLen, 1) + radius)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        val raw = text.substring(start, end)
        val sanitized = sanitizeSnippet(raw)
        return ChatSnippet(prefix + sanitized + suffix, emptyList())
    }

    private fun indexOfIgnoreCase(text: String, token: String): Int {
        if (token.isEmpty() || token.length > text.length) return -1
        for (i in 0..(text.length - token.length)) {
            if (text.regionMatches(i, token, 0, token.length, ignoreCase = true)) return i
        }
        return -1
    }

    private fun sanitizeSnippet(raw: String): String = buildString(raw.length) {
        for (c in raw) {
            append(if (c == '\n' || c == '\r' || c == '\t') ' ' else c)
        }
    }

    private fun highlightsIn(text: String, tokens: List<String>): List<ChatHighlight> {
        if (text.isEmpty() || tokens.isEmpty()) return emptyList()
        val lower = text.lowercase(Locale.ROOT)
        if (lower.length != text.length) return emptyList()
        val raw = mutableListOf<IntRange>()
        for (token in tokens) {
            if (token.isEmpty()) continue
            var from = 0
            while (true) {
                val idx = lower.indexOf(token, from)
                if (idx < 0) break
                raw.add(idx until (idx + token.length))
                from = idx + token.length
            }
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortBy { it.first }
        val merged = mutableListOf<ChatHighlight>()
        var curStart = raw[0].first
        var curEnd = raw[0].last + 1
        for (i in 1 until raw.size) {
            val s = raw[i].first
            val e = raw[i].last + 1
            if (s <= curEnd) {
                if (e > curEnd) curEnd = e
            } else {
                merged.add(ChatHighlight(curStart, curEnd))
                curStart = s
                curEnd = e
            }
        }
        merged.add(ChatHighlight(curStart, curEnd))
        return merged
    }

    // ---------------------------------------------------------------------
    // Папки и операции pin / archive / move-to-folder
    // ---------------------------------------------------------------------

    fun validateState(state: ChatOrgState): ChatOrgResult<ChatOrgState> {
        if (state.folders.size > MAX_FOLDERS) {
            return failure(
                ChatOrgErrorCode.FOLDER_LIMIT_REACHED,
                "Too many folders (max $MAX_FOLDERS)",
                "folders",
            )
        }
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        for (folder in state.folders) {
            if (!FOLDER_ID_REGEX.matches(folder.id)) {
                return failure(
                    ChatOrgErrorCode.INVALID_FOLDER_ID,
                    "Invalid folder id '${folder.id}'",
                    "folders.id",
                )
            }
            if (!ids.add(folder.id)) {
                return failure(
                    ChatOrgErrorCode.DUPLICATE_FOLDER_ID,
                    "Duplicate folder id '${folder.id}'",
                    "folders.id",
                )
            }
            val normalized = normalizeFolderName(folder.name)
            if (folder.name != normalized || normalized.isEmpty() ||
                normalized.length > MAX_FOLDER_NAME_LENGTH
            ) {
                return failure(
                    ChatOrgErrorCode.INVALID_FOLDER_NAME,
                    "Invalid folder name '${folder.name}'",
                    "folders.name",
                )
            }
            if (!names.add(normalized.lowercase(Locale.ROOT))) {
                return failure(
                    ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
                    "Duplicate folder name '$normalized'",
                    "folders.name",
                )
            }
            if (folder.colorArgb != null && folder.colorArgb !in 0L..MAX_COLOR) {
                return failure(
                    ChatOrgErrorCode.INVALID_FOLDER_COLOR,
                    "Folder color out of range",
                    "folders.colorArgb",
                )
            }
        }
        val folderIds = ids
        for ((key, meta) in state.chats) {
            if (key != meta.chatId) {
                return failure(
                    ChatOrgErrorCode.INVALID_STATE,
                    "Metadata key '$key' does not match chatId '${meta.chatId}'",
                    "chats.$key",
                )
            }
            if (!CHAT_ID_REGEX.matches(key)) {
                return failure(
                    ChatOrgErrorCode.INVALID_CHAT_ID,
                    "Invalid chat id '$key'",
                    "chats.$key",
                )
            }
            val folderId = meta.folderId
            if (folderId != null && folderId !in folderIds) {
                return failure(
                    ChatOrgErrorCode.FOLDER_NOT_FOUND,
                    "Folder '$folderId' not found for chat '$key'",
                    "chats.$key.folderId",
                )
            }
        }
        return ChatOrgResult.Success(state)
    }

    fun createFolder(
        state: ChatOrgState,
        name: String,
        id: String? = null,
        colorArgb: Long? = null,
        createdAt: Long = 0L,
    ): ChatOrgResult<ChatOrgState> {
        validateState(state).let { if (it is ChatOrgResult.Failure) return it }
        if (state.folders.size >= MAX_FOLDERS) {
            return failure(
                ChatOrgErrorCode.FOLDER_LIMIT_REACHED,
                "Too many folders (max $MAX_FOLDERS)",
                "folders",
            )
        }
        val normalized = when (val r = validateFolderName(name)) {
            is ChatOrgResult.Success -> r.value
            is ChatOrgResult.Failure -> return r
        }
        val folderId = id ?: UUID.randomUUID().toString()
        if (!FOLDER_ID_REGEX.matches(folderId)) {
            return failure(
                ChatOrgErrorCode.INVALID_FOLDER_ID,
                "Invalid folder id '$folderId'",
                "id",
            )
        }
        if (state.folders.any { it.id == folderId }) {
            return failure(
                ChatOrgErrorCode.DUPLICATE_FOLDER_ID,
                "Folder id '$folderId' already exists",
                "id",
            )
        }
        if (state.folders.any { it.name.lowercase(Locale.ROOT) == normalized.lowercase(Locale.ROOT) }) {
            return failure(
                ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
                "Folder '$normalized' already exists",
                "name",
            )
        }
        if (colorArgb != null && colorArgb !in 0L..MAX_COLOR) {
            return failure(
                ChatOrgErrorCode.INVALID_FOLDER_COLOR,
                "Folder color out of range",
                "colorArgb",
            )
        }
        val folder = ChatFolder(folderId, normalized, colorArgb, createdAt)
        return ChatOrgResult.Success(state.copy(folders = state.folders + folder))
    }

    fun renameFolder(
        state: ChatOrgState,
        folderId: String,
        newName: String,
    ): ChatOrgResult<ChatOrgState> {
        val index = state.folders.indexOfFirst { it.id == folderId }
        if (index < 0) {
            return failure(
                ChatOrgErrorCode.FOLDER_NOT_FOUND,
                "Folder '$folderId' not found",
                "folderId",
            )
        }
        val normalized = when (val r = validateFolderName(newName)) {
            is ChatOrgResult.Success -> r.value
            is ChatOrgResult.Failure -> return r
        }
        val duplicate = state.folders.withIndex().any { (i, folder) ->
            i != index && folder.name.lowercase(Locale.ROOT) == normalized.lowercase(Locale.ROOT)
        }
        if (duplicate) {
            return failure(
                ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
                "Folder '$normalized' already exists",
                "newName",
            )
        }
        val folders = state.folders.toMutableList()
        folders[index] = folders[index].copy(name = normalized)
        return ChatOrgResult.Success(state.copy(folders = folders))
    }

    /** Удаляет папку; чаты из неё становятся без папки (uncategorized). */
    fun deleteFolder(state: ChatOrgState, folderId: String): ChatOrgResult<ChatOrgState> {
        if (state.folders.none { it.id == folderId }) {
            return failure(
                ChatOrgErrorCode.FOLDER_NOT_FOUND,
                "Folder '$folderId' not found",
                "folderId",
            )
        }
        val folders = state.folders.filterNot { it.id == folderId }
        val chats = state.chats.mapValues { (_, meta) ->
            if (meta.folderId == folderId) meta.copy(folderId = null) else meta
        }.filterValues { !it.isDefault }
        return ChatOrgResult.Success(state.copy(folders = folders, chats = chats))
    }

    fun moveToFolder(
        state: ChatOrgState,
        chatId: String,
        folderId: String?,
    ): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        if (folderId != null) {
            if (!FOLDER_ID_REGEX.matches(folderId)) {
                return failure(
                    ChatOrgErrorCode.INVALID_FOLDER_ID,
                    "Invalid folder id '$folderId'",
                    "folderId",
                )
            }
            if (state.folders.none { it.id == folderId }) {
                return failure(
                    ChatOrgErrorCode.FOLDER_NOT_FOUND,
                    "Folder '$folderId' not found",
                    "folderId",
                )
            }
        }
        return ChatOrgResult.Success(
            withMetadata(state, chatId) { it.copy(folderId = folderId) },
        )
    }

    fun pinChat(state: ChatOrgState, chatId: String): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        return ChatOrgResult.Success(withMetadata(state, chatId) { it.copy(pinned = true) })
    }

    fun unpinChat(state: ChatOrgState, chatId: String): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        return ChatOrgResult.Success(withMetadata(state, chatId) { it.copy(pinned = false) })
    }

    /** Архивация снимает pin (архивный чат не должен висеть в закреплённых). */
    fun archiveChat(state: ChatOrgState, chatId: String): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        return ChatOrgResult.Success(
            withMetadata(state, chatId) { it.copy(archived = true, pinned = false) },
        )
    }

    fun unarchiveChat(state: ChatOrgState, chatId: String): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        return ChatOrgResult.Success(withMetadata(state, chatId) { it.copy(archived = false) })
    }

    /** Удаляет метаданные удалённого чата (idempotent). */
    fun removeChat(state: ChatOrgState, chatId: String): ChatOrgResult<ChatOrgState> {
        validateChatId(chatId).let { if (it is ChatOrgResult.Failure) return it }
        if (chatId !in state.chats) return ChatOrgResult.Success(state)
        return ChatOrgResult.Success(state.copy(chats = state.chats - chatId))
    }

    private fun withMetadata(
        state: ChatOrgState,
        chatId: String,
        transform: (ChatMetadata) -> ChatMetadata,
    ): ChatOrgState {
        val current = state.chats[chatId] ?: ChatMetadata(chatId)
        val next = transform(current).copy(chatId = chatId)
        val chats = state.chats.toMutableMap()
        if (next.isDefault) chats.remove(chatId) else chats[chatId] = next
        return state.copy(chats = chats)
    }

    private fun validateFolderName(raw: String): ChatOrgResult<String> {
        val normalized = normalizeFolderName(raw)
        if (normalized.isEmpty()) {
            return failure(
                ChatOrgErrorCode.INVALID_FOLDER_NAME,
                "Folder name must not be blank",
                "name",
            )
        }
        if (normalized.length > MAX_FOLDER_NAME_LENGTH) {
            return failure(
                ChatOrgErrorCode.INVALID_FOLDER_NAME,
                "Folder name is too long (max $MAX_FOLDER_NAME_LENGTH)",
                "name",
            )
        }
        return ChatOrgResult.Success(normalized)
    }

    private fun normalizeFolderName(raw: String): String =
        raw.trim().replace(WHITESPACE_REGEX, " ")

    private fun validateChatId(chatId: String): ChatOrgResult<String> {
        if (!CHAT_ID_REGEX.matches(chatId)) {
            return failure(
                ChatOrgErrorCode.INVALID_CHAT_ID,
                "Invalid chat id '$chatId'",
                "chatId",
            )
        }
        return ChatOrgResult.Success(chatId)
    }

    // ---------------------------------------------------------------------
    // JSON-сериализация метаданных (файл chat_organization.json и т.п.)
    // ---------------------------------------------------------------------

    /**
     * Сериализует состояние в JSON:
     * {"version":1,"folders":[{"id","name","colorArgb","createdAt"}],
     *  "chats":{"chatId":{"pinned":false,"archived":false,"folderId":null}}}
     * Записи чатов с дефолтными метаданными опускаются.
     */
    fun serialize(state: ChatOrgState, pretty: Boolean = false): ChatOrgResult<String> {
        val valid = validateState(state)
        if (valid is ChatOrgResult.Failure) return valid
        return try {
            val foldersArr = JSONArray()
            for (folder in state.folders) {
                val obj = JSONObject()
                    .put("id", folder.id)
                    .put("name", folder.name)
                    .put("createdAt", folder.createdAt)
                if (folder.colorArgb != null) {
                    obj.put("colorArgb", folder.colorArgb)
                } else {
                    obj.put("colorArgb", JSONObject.NULL)
                }
                foldersArr.put(obj)
            }
            val chatsObj = JSONObject()
            for (chatId in state.chats.keys.sorted()) {
                val meta = state.chats.getValue(chatId)
                if (meta.isDefault) continue
                val obj = JSONObject()
                    .put("pinned", meta.pinned)
                    .put("archived", meta.archived)
                if (meta.folderId != null) {
                    obj.put("folderId", meta.folderId)
                } else {
                    obj.put("folderId", JSONObject.NULL)
                }
                chatsObj.put(chatId, obj)
            }
            val root = JSONObject()
                .put("version", STATE_VERSION)
                .put("folders", foldersArr)
                .put("chats", chatsObj)
            ChatOrgResult.Success(if (pretty) root.toString(2) else root.toString())
        } catch (e: Exception) {
            failure(ChatOrgErrorCode.INVALID_JSON, "Failed to serialize state: ${e.message}")
        }
    }

    /** Обратная операция к [serialize] со строгой валидацией и structured-ошибками. */
    fun deserialize(json: String): ChatOrgResult<ChatOrgState> = try {
        if (json.isBlank()) parseFail(ChatOrgErrorCode.INVALID_JSON, "Organization JSON is empty")
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Malformed organization JSON: ${e.message}")
        }
        val versionValue = root.opt("version")
        if (versionValue !is Number || versionValue.toDouble() != versionValue.toLong().toDouble()) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field 'version' must be an integer", "version")
        }
        val versionLong = versionValue.toLong()
        if (versionLong != STATE_VERSION.toLong()) {
            parseFail(
                ChatOrgErrorCode.UNSUPPORTED_VERSION,
                "Unsupported state version $versionLong (expected $STATE_VERSION)",
                "version",
            )
        }
        val version = versionLong.toInt()
        val folders = mutableListOf<ChatFolder>()
        val foldersValue = root.opt("folders")
        if (foldersValue != null && foldersValue != JSONObject.NULL) {
            if (foldersValue !is JSONArray) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Field 'folders' must be an array", "folders")
            }
            for (i in 0 until foldersValue.length()) {
                val item = foldersValue.opt(i)
                if (item !is JSONObject) {
                    parseFail(
                        ChatOrgErrorCode.INVALID_JSON,
                        "folders[$i] must be an object",
                        "folders[$i]",
                    )
                }
                val id = readRequiredString(item, "id", "folders[$i].id")
                val name = readRequiredString(item, "name", "folders[$i].name")
                val color = readOptionalLong(item, "colorArgb", "folders[$i].colorArgb")
                val createdAt = readOptionalLong(item, "createdAt", "folders[$i].createdAt") ?: 0L
                folders.add(ChatFolder(id, name, color, createdAt))
            }
        }
        val chats = linkedMapOf<String, ChatMetadata>()
        val chatsValue = root.opt("chats")
        if (chatsValue != null && chatsValue != JSONObject.NULL) {
            if (chatsValue !is JSONObject) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Field 'chats' must be an object", "chats")
            }
            val keys = chatsValue.keys()
            while (keys.hasNext()) {
                val chatId = keys.next()
                val item = chatsValue.opt(chatId)
                if (item !is JSONObject) {
                    parseFail(
                        ChatOrgErrorCode.INVALID_JSON,
                        "chats.$chatId must be an object",
                        "chats.$chatId",
                    )
                }
                val pinned = readOptionalBoolean(item, "pinned", "chats.$chatId.pinned") ?: false
                val archived = readOptionalBoolean(item, "archived", "chats.$chatId.archived") ?: false
                val folderId = readOptionalString(item, "folderId", "chats.$chatId.folderId")
                val meta = ChatMetadata(chatId, pinned, archived, folderId)
                if (!meta.isDefault) chats[chatId] = meta
            }
        }
        val state = ChatOrgState(folders = folders, chats = chats)
        when (val valid = validateState(state)) {
            is ChatOrgResult.Success -> ChatOrgResult.Success(state)
            is ChatOrgResult.Failure -> valid
        }
    } catch (e: OrgParseException) {
        ChatOrgResult.Failure(e.error)
    } catch (e: Exception) {
        ChatOrgResult.Failure(
            ChatOrgError(ChatOrgErrorCode.INVALID_JSON, "Malformed organization JSON: ${e.message}"),
        )
    }

    private fun parseConversationObject(root: JSONObject): ChatDocument {
        val id = readRequiredString(root, "id", "id")
        if (id.isBlank()) parseFail(ChatOrgErrorCode.INVALID_CHAT_ID, "Chat id must not be blank", "id")
        val title = readOptionalString(root, "title", "title") ?: ""
        val createdAt = readOptionalLong(root, "createdAt", "createdAt") ?: 0L
        val updatedAt = readOptionalLong(root, "updatedAt", "updatedAt") ?: 0L
        val messages = mutableListOf<ChatSearchMessage>()
        val messagesValue = root.opt("messages")
        if (messagesValue != null && messagesValue != JSONObject.NULL) {
            if (messagesValue !is JSONArray) {
                parseFail(ChatOrgErrorCode.INVALID_JSON, "Field 'messages' must be an array", "messages")
            }
            for (i in 0 until messagesValue.length()) {
                val m = messagesValue.opt(i)
                if (m !is JSONObject) {
                    parseFail(
                        ChatOrgErrorCode.INVALID_JSON,
                        "messages[$i] must be an object",
                        "messages[$i]",
                    )
                }
                val path = "messages[$i]"
                val mId = readOptionalLong(m, "id", "$path.id") ?: i.toLong()
                val roleRaw = readOptionalString(m, "role", "$path.role") ?: "AGENT"
                val author = if (roleRaw == "USER") ChatAuthor.USER else ChatAuthor.AGENT
                val ts = readOptionalLong(m, "ts", "$path.ts")
                    ?: readOptionalLong(m, "createdAt", "$path.createdAt")
                    ?: 0L
                val model = readOptionalString(m, "model", "$path.model") ?: ""
                val texts = mutableListOf<String>()
                val thinkings = mutableListOf<String>()
                val attachments = mutableListOf<String>()
                val partsValue = m.opt("parts")
                if (partsValue != null && partsValue != JSONObject.NULL) {
                    if (partsValue !is JSONArray) {
                        parseFail(
                            ChatOrgErrorCode.INVALID_JSON,
                            "$path.parts must be an array",
                            "$path.parts",
                        )
                    }
                    for (j in 0 until partsValue.length()) {
                        val p = partsValue.opt(j)
                        if (p !is JSONObject) {
                            parseFail(
                                ChatOrgErrorCode.INVALID_JSON,
                                "$path.parts[$j] must be an object",
                                "$path.parts[$j]",
                            )
                        }
                        val pPath = "$path.parts[$j]"
                        val type = readOptionalString(p, "type", "$pPath.type") ?: "text"
                        when (type) {
                            "thinking" -> readOptionalString(p, "text", "$pPath.text")
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { thinkings.add(it) }
                            "attachment" -> readOptionalString(p, "name", "$pPath.name")
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { attachments.add(it) }
                            "tool" -> Unit
                            else -> readOptionalString(p, "text", "$pPath.text")
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { texts.add(it) }
                        }
                    }
                } else {
                    readOptionalString(m, "text", "$path.text")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { texts.add(it) }
                    readOptionalString(m, "thinking", "$path.thinking")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { thinkings.add(it) }
                }
                messages.add(
                    ChatSearchMessage(
                        id = mId,
                        author = author,
                        text = texts.joinToString("\n"),
                        thinking = thinkings.joinToString("\n"),
                        createdAt = ts,
                        model = model,
                        attachments = attachments,
                    ),
                )
            }
        }
        return ChatDocument(
            id = id,
            title = title,
            createdAt = createdAt,
            updatedAt = updatedAt,
            messages = messages,
        )
    }

    private fun readRequiredString(obj: JSONObject, key: String, field: String): String {
        val value = obj.opt(key)
        if (value == null || value == JSONObject.NULL) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' is required", field)
        }
        if (value !is String) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' must be a string", field)
        }
        return value
    }

    private fun readOptionalString(obj: JSONObject, key: String, field: String): String? {
        val value = obj.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        if (value !is String) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' must be a string", field)
        }
        return value
    }

    private fun readOptionalLong(obj: JSONObject, key: String, field: String): Long? {
        val value = obj.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        if (value !is Number) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' must be a number", field)
        }
        val asDouble = value.toDouble()
        val asLong = value.toLong()
        if (asDouble.isNaN() || asDouble.isInfinite() || asDouble != asLong.toDouble()) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' must be an integer", field)
        }
        return asLong
    }

    private fun readOptionalBoolean(obj: JSONObject, key: String, field: String): Boolean? {
        val value = obj.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        if (value !is Boolean) {
            parseFail(ChatOrgErrorCode.INVALID_JSON, "Field '$field' must be a boolean", field)
        }
        return value
    }

    private fun failure(code: ChatOrgErrorCode, message: String, field: String? = null): ChatOrgResult.Failure =
        ChatOrgResult.Failure(ChatOrgError(code, message, field))

    private fun parseFail(code: ChatOrgErrorCode, message: String, field: String? = null): Nothing =
        throw OrgParseException(ChatOrgError(code, message, field))

    private class OrgParseException(val error: ChatOrgError) : Exception(error.message)
}
