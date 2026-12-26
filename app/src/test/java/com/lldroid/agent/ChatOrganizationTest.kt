package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ChatOrganizationTest {

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun <T> ChatOrgResult<T>.ok(): T {
        assertTrue("expected Success but was $this", this is ChatOrgResult.Success)
        @Suppress("UNCHECKED_CAST")
        return (this as ChatOrgResult.Success<T>).value
    }

    private fun <T> ChatOrgResult<T>.fail(): ChatOrgError {
        assertTrue("expected Failure but was $this", this is ChatOrgResult.Failure)
        return (this as ChatOrgResult.Failure).error
    }

    private fun message(
        id: Long,
        author: ChatAuthor,
        text: String = "",
        thinking: String = "",
        attachments: List<String> = emptyList(),
        createdAt: Long = 0L,
    ) = ChatSearchMessage(
        id = id,
        author = author,
        text = text,
        thinking = thinking,
        attachments = attachments,
        createdAt = createdAt,
    )

    private fun document(
        id: String,
        title: String,
        updatedAt: Long,
        vararg messages: ChatSearchMessage,
        createdAt: Long = 0L,
    ) = ChatDocument(
        id = id,
        title = title,
        createdAt = createdAt,
        updatedAt = updatedAt,
        messages = messages.toList(),
    )

    private fun folderState(vararg folders: ChatFolder): ChatOrgState =
        ChatOrgState(folders = folders.toList())

    // ------------------------------------------------------------------
    // Search: query, snippets, highlights
    // ------------------------------------------------------------------

    @Test
    fun searchMatchesTitleAndMessagesWithSnippetsAndHighlights() {
        val docs = listOf(
            document(
                "c1", "Настройки Android", 300,
                message(1, ChatAuthor.USER, "Открой настройки и проверь Wi-Fi"),
                message(2, ChatAuthor.AGENT, "Готово"),
            ),
            document(
                "c2", "Погода", 200,
                message(1, ChatAuthor.USER, "Какая погода?"),
                message(2, ChatAuthor.AGENT, "Настройки не требуются"),
            ),
            document(
                "c3", "Другое", 100,
                message(1, ChatAuthor.USER, "Расскажи про android"),
            ),
        )

        val response = ChatOrganization.search(
            docs,
            query = ChatSearchQuery(text = "НАСТРОЙКИ"),
        ).ok()

        assertEquals(2, response.totalHits)
        val c1 = response.hits.first { it.chatId == "c1" }
        val c2 = response.hits.first { it.chatId == "c2" }
        assertTrue(c1.titleMatch)
        assertEquals(listOf(ChatHighlight(0, 9)), c1.titleHighlights)
        assertEquals(1, c1.messageHits.size)
        val snippet = c1.messageHits[0].snippet
        assertTrue(snippet.text.contains("настройки"))
        val range = snippet.highlights.single()
        assertEquals("настройки", snippet.text.substring(range.start, range.end).lowercase(Locale.ROOT))

        assertFalse(c2.titleMatch)
        assertTrue(c2.titleHighlights.isEmpty())
        assertEquals(1, c2.messageHits.size)
        assertTrue(c2.messageHits[0].snippet.text.contains("Настройки"))
        assertTrue("title match should outrank message-only", c1.score > c2.score)

        // Pinned/updated fields are filled from state.
        assertFalse(c1.pinned)
        assertFalse(c1.archived)
        assertNull(c1.folderId)
    }

    @Test
    fun searchTokensAreAndCaseInsensitiveWithinField() {
        val docs = listOf(
            document(
                "a", "Рабочий чат", 10,
                message(1, ChatAuthor.USER, "Открой ANDROID настройки"),
            ),
            document(
                "b", "Другой", 20,
                message(1, ChatAuthor.USER, "android без второго слова"),
                message(2, ChatAuthor.USER, "настройки в другом сообщении"),
            ),
        )

        val hit = ChatOrganization.search(docs, query = ChatSearchQuery(text = "android настройки")).ok()
        assertEquals(1, hit.totalHits)
        assertEquals("a", hit.hits.single().chatId)
        assertEquals(1, hit.hits.single().messageHits.size)
        assertEquals(2, hit.hits.single().messageHits[0].matchedTerms)
        assertEquals(2, hit.hits.single().messageHits[0].snippet.highlights.size)

        val none = ChatOrganization.search(docs, query = ChatSearchQuery(text = "android отсутствует")).ok()
        assertEquals(0, none.totalHits)
        assertTrue(none.hits.isEmpty())
        assertFalse(none.hasMore)
    }

    @Test
    fun snippetWindowSanitizesNewlinesAndAddsEllipsis() {
        val prefix = "a".repeat(100) + "\n"
        val suffix = "\n" + "b".repeat(100)
        val text = prefix + "Needle" + suffix
        val snippet = ChatOrganization.buildSnippet(text, listOf("needle"), radius = 20)
        assertNotNull(snippet)
        snippet!!
        assertTrue(snippet.text.startsWith("…"))
        assertTrue(snippet.text.endsWith("…"))
        assertFalse(snippet.text.contains('\n'))
        val range = snippet.highlights.single()
        assertEquals("needle", snippet.text.substring(range.start, range.end).lowercase(Locale.ROOT))
        assertTrue(snippet.text.length <= 20 + "Needle".length + 20 + 2)

        assertNull(ChatOrganization.buildSnippet(text, listOf("missing"), 20))
        assertNull(ChatOrganization.buildSnippet("", listOf("x"), 20))
    }

    // ------------------------------------------------------------------
    // Filters
    // ------------------------------------------------------------------

    private fun filterFixture(): Pair<List<ChatDocument>, ChatOrgState> {
        val docs = listOf(
            document(
                "a", "Alpha", 500,
                message(1, ChatAuthor.USER, "секрет alpha"),
                message(2, ChatAuthor.AGENT, "ответ"),
            ),
            document(
                "b", "Beta", 400,
                message(1, ChatAuthor.USER, "секрет beta"),
            ),
            document(
                "c", "Gamma", 300,
                message(1, ChatAuthor.AGENT, "секрет gamma", thinking = "мысль про дельту"),
            ),
            document(
                "d", "Delta", 100,
                message(1, ChatAuthor.USER, "обычное сообщение"),
            ),
            document(
                "e", "Epsilon", 50,
                message(1, ChatAuthor.USER, "секрет epsilon"),
            ),
        )
        val state = ChatOrgState(
            folders = listOf(
                ChatFolder("work", "Работа"),
                ChatFolder("home", "Дом"),
            ),
            chats = mapOf(
                "a" to ChatMetadata("a", pinned = true, folderId = "work"),
                "b" to ChatMetadata("b", archived = true, folderId = "work"),
                "c" to ChatMetadata("c", pinned = true, folderId = "work"),
                "d" to ChatMetadata("d", folderId = "home"),
            ),
        )
        return docs to state
    }

    @Test
    fun archiveFilterExcludesIncludesOrOnlyArchived() {
        val (docs, state) = filterFixture()
        val defaultIds = ChatOrganization.search(docs, state).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "c", "d", "e"), defaultIds)

        val all = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(archive = ArchiveFilter.INCLUDE)),
        ).ok().hits.map { it.chatId }.toSet()
        assertEquals(setOf("a", "b", "c", "d", "e"), all)

        val only = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(archive = ArchiveFilter.ONLY)),
        ).ok()
        assertEquals(listOf("b"), only.hits.map { it.chatId })
        assertTrue(only.hits.single().archived)
    }

    @Test
    fun folderAndPinnedFilters() {
        val (docs, state) = filterFixture()
        val work = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(folder = ChatFolderFilter.Folder("work"))),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "c"), work)

        val home = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(folder = ChatFolderFilter.Folder("home"))),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("d"), home)

        val uncategorized = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(folder = ChatFolderFilter.Uncategorized)),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("e"), uncategorized)

        val pinned = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(pinned = PinnedFilter.PINNED_ONLY)),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "c"), pinned)

        val unpinned = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(pinned = PinnedFilter.UNPINNED_ONLY)),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("d", "e"), unpinned)
    }

    @Test
    fun roleDateAndThinkingFilters() {
        val (docs, state) = filterFixture()

        val userOnly = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(
                text = "секрет",
                filter = ChatFilter(roles = setOf(ChatAuthor.USER)),
            ),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "e"), userOnly)

        val agentOnly = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(
                text = "секрет",
                filter = ChatFilter(roles = setOf(ChatAuthor.AGENT)),
            ),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("c"), agentOnly)

        val dateRange = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(updatedAfter = 300, updatedBefore = 500)),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "c"), dateRange)

        val after = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(updatedAfter = 350)),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a"), after)

        val afterWithArchived = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(
                filter = ChatFilter(updatedAfter = 350, archive = ArchiveFilter.INCLUDE),
            ),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("a", "b"), afterWithArchived)

        val thinkingOff = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(text = "мысль"),
        ).ok()
        assertEquals(0, thinkingOff.totalHits)

        val thinkingOn = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(
                text = "мысль",
                filter = ChatFilter(includeThinking = true),
            ),
        ).ok()
        assertEquals(listOf("c"), thinkingOn.hits.map { it.chatId })
        assertEquals(ChatAuthor.AGENT, thinkingOn.hits.single().messageHits.single().author)
    }

    @Test
    fun folderFilterValidatesFolderExistenceAndId() {
        val (docs, state) = filterFixture()
        val missing = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(folder = ChatFolderFilter.Folder("nope"))),
        ).fail()
        assertEquals(ChatOrgErrorCode.FOLDER_NOT_FOUND, missing.code)

        val invalid = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(filter = ChatFilter(folder = ChatFolderFilter.Folder("bad id!"))),
        ).fail()
        assertEquals(ChatOrgErrorCode.INVALID_FOLDER_ID, invalid.code)
    }

    // ------------------------------------------------------------------
    // Sorting
    // ------------------------------------------------------------------

    @Test
    fun sortingKeepsPinnedOnTopThenOrdersByMode() {
        val docs = listOf(
            document("p1", "Zeta", 100),
            document("p2", "Alpha", 300),
            document("n1", "Beta", 500),
            document("n2", "Gamma", 400),
        )
        val state = filterFixture().second
        val sortingState = ChatOrgState(
            folders = state.folders,
            chats = mapOf(
                "p1" to ChatMetadata("p1", pinned = true),
                "p2" to ChatMetadata("p2", pinned = true),
            ),
        )

        val recent = ChatOrganization.search(
            docs, sortingState,
            ChatSearchQuery(sort = ChatSortOrder.UPDATED_DESC),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("p2", "p1", "n1", "n2"), recent)

        val oldest = ChatOrganization.search(
            docs, sortingState,
            ChatSearchQuery(sort = ChatSortOrder.UPDATED_ASC),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("p1", "p2", "n2", "n1"), oldest)

        val titleAsc = ChatOrganization.search(
            docs, sortingState,
            ChatSearchQuery(sort = ChatSortOrder.TITLE_ASC),
        ).ok().hits.map { it.chatId }
        // pinned first: Alpha(p2), Zeta(p1); then non-pinned by title: Beta(n1), Gamma(n2)
        assertEquals(listOf("p2", "p1", "n1", "n2"), titleAsc)

        val titleDesc = ChatOrganization.search(
            docs, sortingState,
            ChatSearchQuery(sort = ChatSortOrder.TITLE_DESC),
        ).ok().hits.map { it.chatId }
        assertEquals(listOf("p1", "p2", "n2", "n1"), titleDesc)
    }

    // ------------------------------------------------------------------
    // Limits, pagination, validation errors
    // ------------------------------------------------------------------

    @Test
    fun limitsAndPaginationReportTotalAndHasMore() {
        val docs = (1..5).map { i ->
            document(
                "c$i", "Chat $i", (i * 10).toLong(),
                message(1, ChatAuthor.USER, "needle in chat $i ".repeat(3)),
            )
        }
        val state = ChatOrgState()

        val first = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(text = "needle", limit = 2, offset = 0),
        ).ok()
        assertEquals(5, first.totalHits)
        assertEquals(2, first.hits.size)
        assertTrue(first.hasMore)
        assertEquals(listOf("c5", "c4"), first.hits.map { it.chatId })

        val last = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(text = "needle", limit = 2, offset = 4),
        ).ok()
        assertEquals(5, last.totalHits)
        assertEquals(listOf("c1"), last.hits.map { it.chatId })
        assertFalse(last.hasMore)

        val beyond = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(text = "needle", limit = 2, offset = 10),
        ).ok()
        assertEquals(5, beyond.totalHits)
        assertTrue(beyond.hits.isEmpty())
        assertFalse(beyond.hasMore)

        val manyMessages = listOf(
            document(
                "m", "Multi", 1,
                message(1, ChatAuthor.USER, "needle one"),
                message(2, ChatAuthor.USER, "needle two"),
                message(3, ChatAuthor.USER, "needle three"),
            ),
        )
        val capped = ChatOrganization.search(
            manyMessages, state,
            ChatSearchQuery(text = "needle", maxMessageHitsPerChat = 2),
        ).ok().hits.single()
        assertEquals(3, capped.totalMessageMatches)
        assertEquals(2, capped.messageHits.size)
    }

    @Test
    fun searchValidationReturnsStructuredErrors() {
        val docs = emptyList<ChatDocument>()
        val state = ChatOrgState()
        assertEquals(
            ChatOrgErrorCode.INVALID_QUERY,
            ChatOrganization.search(
                docs, state,
                ChatSearchQuery(text = "x".repeat(ChatOrganization.MAX_QUERY_LENGTH + 1)),
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_LIMIT,
            ChatOrganization.search(docs, state, ChatSearchQuery(limit = 0)).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_LIMIT,
            ChatOrganization.search(
                docs, state,
                ChatSearchQuery(limit = ChatOrganization.MAX_SEARCH_LIMIT + 1),
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_OFFSET,
            ChatOrganization.search(docs, state, ChatSearchQuery(offset = -1)).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_SNIPPET_RADIUS,
            ChatOrganization.search(docs, state, ChatSearchQuery(snippetRadius = 5)).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_MESSAGE_LIMIT,
            ChatOrganization.search(docs, state, ChatSearchQuery(maxMessageHitsPerChat = 0)).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_DATE_RANGE,
            ChatOrganization.search(
                docs, state,
                ChatSearchQuery(filter = ChatFilter(updatedAfter = 20, updatedBefore = 10)),
            ).fail().code,
        )
    }

    // ------------------------------------------------------------------
    // Folders
    // ------------------------------------------------------------------

    @Test
    fun folderCreateRenameDeleteAndValidation() {
        val initial = ChatOrgState()
        val created = ChatOrganization.createFolder(
            initial,
            name = "  Work   stuff ",
            id = "work",
            colorArgb = 0xFF3366CCL,
            createdAt = 42L,
        ).ok()
        val folder = created.folders.single()
        assertEquals("work", folder.id)
        assertEquals("Work stuff", folder.name)
        assertEquals(0xFF3366CCL, folder.colorArgb)
        assertEquals(42L, folder.createdAt)

        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
            ChatOrganization.createFolder(created, "work STUFF", id = "w2").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_NAME,
            ChatOrganization.createFolder(created, "   ").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_NAME,
            ChatOrganization.createFolder(created, "x".repeat(ChatOrganization.MAX_FOLDER_NAME_LENGTH + 1))
                .fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_ID,
            ChatOrganization.createFolder(created, "New", id = "bad id!").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_ID,
            ChatOrganization.createFolder(created, "New", id = "work").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_COLOR,
            ChatOrganization.createFolder(created, "New", id = "n", colorArgb = -1L).fail().code,
        )

        val renamed = ChatOrganization.renameFolder(created, "work", "Projects").ok()
        assertEquals("Projects", renamed.folders.single().name)
        assertEquals(
            ChatOrgErrorCode.FOLDER_NOT_FOUND,
            ChatOrganization.renameFolder(created, "missing", "Other").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_NAME,
            ChatOrganization.renameFolder(created, "work", " ").fail().code,
        )

        val withHome = ChatOrganization.createFolder(renamed, "Дом", id = "home").ok()
        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
            ChatOrganization.renameFolder(withHome, "home", "projects").fail().code,
        )

        // Автогенерация id.
        val generated = ChatOrganization.createFolder(initial, "Авто").ok()
        assertTrue(generated.folders.single().id.isNotBlank())

        // Лимит папок.
        var many = ChatOrgState()
        for (i in 0 until ChatOrganization.MAX_FOLDERS) {
            many = ChatOrganization.createFolder(many, "Folder $i", id = "f$i").ok()
        }
        assertEquals(
            ChatOrgErrorCode.FOLDER_LIMIT_REACHED,
            ChatOrganization.createFolder(many, "One more", id = "extra").fail().code,
        )
    }

    @Test
    fun deleteFolderMovesChatsToUncategorized() {
        val state = ChatOrgState(
            folders = listOf(ChatFolder("work", "Работа"), ChatFolder("home", "Дом")),
            chats = mapOf(
                "a" to ChatMetadata("a", pinned = true, folderId = "work"),
                "b" to ChatMetadata("b", folderId = "work"),
                "c" to ChatMetadata("c", folderId = "home"),
            ),
        )
        val result = ChatOrganization.deleteFolder(state, "work").ok()
        assertEquals(listOf("home"), result.folders.map { it.id })
        assertEquals(ChatMetadata("a", pinned = true, folderId = null), result.metadata("a"))
        assertEquals("b", result.metadata("b").chatId)
        assertNull(result.folderOf("b"))
        assertFalse(result.chats.containsKey("b"))
        assertEquals("home", result.folderOf("c"))
        assertEquals(
            ChatOrgErrorCode.FOLDER_NOT_FOUND,
            ChatOrganization.deleteFolder(state, "missing").fail().code,
        )
    }

    // ------------------------------------------------------------------
    // Pin / archive / move / remove
    // ------------------------------------------------------------------

    @Test
    fun pinArchiveMoveOperationsPreserveInvariants() {
        var state = ChatOrganization.createFolder(ChatOrgState(), "Работа", id = "work").ok()

        state = ChatOrganization.pinChat(state, "c1").ok()
        assertTrue(state.isPinned("c1"))

        state = ChatOrganization.moveToFolder(state, "c1", "work").ok()
        assertEquals("work", state.folderOf("c1"))
        assertTrue("move must preserve pin", state.isPinned("c1"))

        state = ChatOrganization.archiveChat(state, "c1").ok()
        assertTrue(state.isArchived("c1"))
        assertFalse("archive must unpin", state.isPinned("c1"))
        assertEquals("work", state.folderOf("c1"))

        state = ChatOrganization.unarchiveChat(state, "c1").ok()
        assertFalse(state.isArchived("c1"))
        assertFalse(state.isPinned("c1"))
        assertEquals("work", state.folderOf("c1"))

        state = ChatOrganization.unpinChat(state, "c1").ok()
        assertEquals(ChatMetadata("c1", folderId = "work"), state.metadata("c1"))
        assertTrue(state.chats.containsKey("c1"))

        state = ChatOrganization.moveToFolder(state, "c1", null).ok()
        assertFalse("default metadata should be pruned", state.chats.containsKey("c1"))

        // Идемпотентность на пустых метаданных.
        val pinnedAgain = ChatOrganization.pinChat(ChatOrgState(), "c2").ok()
        val unpinned = ChatOrganization.unpinChat(pinnedAgain, "c2").ok()
        assertTrue(unpinned.chats.isEmpty())
        val archivedAgain = ChatOrganization.archiveChat(ChatOrgState(), "c3").ok()
        assertTrue(archivedAgain.isArchived("c3"))
        assertFalse(archivedAgain.isPinned("c3"))
        val unarchived = ChatOrganization.unarchiveChat(archivedAgain, "c3").ok()
        assertTrue(unarchived.chats.isEmpty())

        assertEquals(
            ChatOrgErrorCode.FOLDER_NOT_FOUND,
            ChatOrganization.moveToFolder(state, "c1", "missing").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_ID,
            ChatOrganization.moveToFolder(state, "c1", "bad id").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_CHAT_ID,
            ChatOrganization.pinChat(state, "bad id!").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_CHAT_ID,
            ChatOrganization.moveToFolder(state, "bad id!", null).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_CHAT_ID,
            ChatOrganization.archiveChat(state, "").fail().code,
        )

        val removed = ChatOrganization.removeChat(pinnedAgain, "c2").ok()
        assertTrue(removed.chats.isEmpty())
        assertTrue(ChatOrganization.removeChat(removed, "absent").isSuccess)
    }

    @Test
    fun pinArchiveAffectSearchVisibilityAndFlagFields() {
        val docs = listOf(
            document("a", "Alpha", 100, message(1, ChatAuthor.USER, "текст")),
            document("b", "Beta", 200, message(1, ChatAuthor.USER, "текст")),
        )
        var state = ChatOrganization.createFolder(ChatOrgState(), "Папка", id = "f").ok()
        state = ChatOrganization.pinChat(state, "a").ok()
        state = ChatOrganization.moveToFolder(state, "a", "f").ok()
        state = ChatOrganization.archiveChat(state, "b").ok()

        val visible = ChatOrganization.search(docs, state, ChatSearchQuery(text = "текст")).ok()
        assertEquals(listOf("a"), visible.hits.map { it.chatId })
        val hit = visible.hits.single()
        assertTrue(hit.pinned)
        assertFalse(hit.archived)
        assertEquals("f", hit.folderId)

        val archived = ChatOrganization.search(
            docs, state,
            ChatSearchQuery(
                text = "текст",
                filter = ChatFilter(archive = ArchiveFilter.ONLY),
            ),
        ).ok().hits.single()
        assertEquals("b", archived.chatId)
        assertTrue(archived.archived)
        assertFalse(archived.pinned)
    }

    // ------------------------------------------------------------------
    // JSON serialization
    // ------------------------------------------------------------------

    @Test
    fun serializeAndDeserializeRoundTrip() {
        val state = ChatOrgState(
            folders = listOf(
                ChatFolder("work", "Работа", 0xFF3366CCL, 10L),
                ChatFolder("home", "Дом", null, 20L),
            ),
            chats = mapOf(
                "a" to ChatMetadata("a", pinned = true, folderId = "work"),
                "b" to ChatMetadata("b", archived = true),
                "c" to ChatMetadata("c", folderId = "home"),
                "d" to ChatMetadata("d"), // default -> должен опускаться
            ),
        )
        val json = ChatOrganization.serialize(state).ok()
        val root = JSONObject(json)
        assertEquals(ChatOrganization.STATE_VERSION, root.getInt("version"))
        assertEquals(2, root.getJSONArray("folders").length())
        val chats = root.getJSONObject("chats")
        assertTrue(chats.has("a"))
        assertTrue(chats.has("b"))
        assertTrue(chats.has("c"))
        assertFalse("default metadata should be omitted", chats.has("d"))
        assertTrue(chats.getJSONObject("b").isNull("folderId"))

        val restored = ChatOrganization.deserialize(json).ok()
        assertEquals(state.folders, restored.folders)
        assertEquals(
            mapOf("a" to state.chats.getValue("a"), "b" to state.chats.getValue("b"), "c" to state.chats.getValue("c")),
            restored.chats,
        )
        // Повторная сериализация стабильна.
        assertEquals(json, ChatOrganization.serialize(restored).ok())

        val pretty = ChatOrganization.serialize(restored, pretty = true).ok()
        assertTrue(pretty.contains("\n"))
        assertEquals(restored, ChatOrganization.deserialize(pretty).ok())

        // Минимальный JSON без необязательных полей.
        assertEquals(
            ChatOrgState(),
            ChatOrganization.deserialize("""{"version":1}""").ok(),
        )
    }

    @Test
    fun deserializeAndValidateReturnStructuredErrors() {
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize("").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize("{bad").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize("""{"folders":[]}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.UNSUPPORTED_VERSION,
            ChatOrganization.deserialize("""{"version":2,"folders":[],"chats":{}}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize("""{"version":1.5}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize("""{"version":1,"folders":{}}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_ID,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[{"id":"f","name":"A"},{"id":"f","name":"B"}]}""",
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_NAME,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[{"id":"f1","name":"A"},{"id":"f2","name":"a"}]}""",
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.FOLDER_NOT_FOUND,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[],"chats":{"c":{"folderId":"missing"}}}""",
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[],"chats":{"c":{"pinned":"yes"}}}""",
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_NAME,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[{"id":"f","name":"  "}]}""",
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_COLOR,
            ChatOrganization.deserialize(
                """{"version":1,"folders":[{"id":"f","name":"A","colorArgb":-5}]}""",
            ).fail().code,
        )
    }

    @Test
    fun validateStateRejectsCorruptStates() {
        assertEquals(
            ChatOrgErrorCode.DUPLICATE_FOLDER_ID,
            ChatOrganization.validateState(
                ChatOrgState(folders = listOf(ChatFolder("f", "A"), ChatFolder("f", "B"))),
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_FOLDER_NAME,
            ChatOrganization.validateState(
                ChatOrgState(folders = listOf(ChatFolder("f", " A "))),
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_CHAT_ID,
            ChatOrganization.validateState(
                ChatOrgState(chats = mapOf("bad id" to ChatMetadata("bad id"))),
            ).fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_STATE,
            ChatOrganization.validateState(
                ChatOrgState(chats = mapOf("key" to ChatMetadata("other"))),
            ).fail().code,
        )
        val corrupt = ChatOrgState(
            chats = mapOf("a" to ChatMetadata("a", pinned = true)),
        )
        val serializedCorrupt = ChatOrgState(
            folders = emptyList(),
            chats = mapOf("a" to ChatMetadata("a", folderId = "ghost")),
        )
        assertEquals(
            ChatOrgErrorCode.FOLDER_NOT_FOUND,
            ChatOrganization.serialize(serializedCorrupt).fail().code,
        )
        assertTrue(ChatOrganization.serialize(corrupt).isSuccess)
    }

    // ------------------------------------------------------------------
    // Adapters: ChatModels / ConversationStore JSON
    // ------------------------------------------------------------------

    @Test
    fun adapterFromConversationMapsPartsRolesAndAttachments() {
        val conversation = Conversation(
            id = "conv-1",
            title = "Проверка адаптера",
            createdAt = 1000L,
            updatedAt = 2000L,
            messages = listOf(
                ChatMessage(id = 0L, role = ChatRole.AGENT),
                ChatMessage(
                    id = 1L,
                    role = ChatRole.USER,
                    parts = listOf(
                        ChatPart.Text("Открой настройки"),
                        ChatPart.AttachmentPart(
                            Attachment("/tmp/screen.png", "screen.png", "image/png", 10L),
                        ),
                    ),
                    createdAt = 1100L,
                ),
                ChatMessage(
                    id = 2L,
                    role = ChatRole.AGENT,
                    parts = listOf(
                        ChatPart.Thinking("скрытый план"),
                        ChatPart.Tool(ToolCard("launch_app", "OK", true)),
                        ChatPart.Text("Готово"),
                    ),
                    createdAt = 1200L,
                    model = "deepseek-flash",
                ),
            ),
        )

        val doc = ChatOrganization.fromConversation(conversation)
        assertEquals("conv-1", doc.id)
        assertEquals("Проверка адаптера", doc.title)
        assertEquals(3, doc.messages.size)
        assertEquals(ChatAuthor.USER, doc.messages[1].author)
        assertEquals("Открой настройки", doc.messages[1].text)
        assertEquals(listOf("screen.png"), doc.messages[1].attachments)
        assertEquals(ChatAuthor.AGENT, doc.messages[2].author)
        assertEquals("Готово", doc.messages[2].text)
        assertEquals("скрытый план", doc.messages[2].thinking)
        assertEquals("deepseek-flash", doc.messages[2].model)
        assertEquals(1200L, doc.messages[2].createdAt)

        val byAttachment = ChatOrganization.search(
            listOf(doc),
            query = ChatSearchQuery(text = "screen.png"),
        ).ok()
        assertEquals("conv-1", byAttachment.hits.single().chatId)

        val thinkingOff = ChatOrganization.search(
            listOf(doc),
            query = ChatSearchQuery(text = "план"),
        ).ok()
        assertEquals(0, thinkingOff.totalHits)

        val thinkingOn = ChatOrganization.search(
            listOf(doc),
            query = ChatSearchQuery(
                text = "план",
                filter = ChatFilter(includeThinking = true),
            ),
        ).ok()
        assertEquals(1, thinkingOn.hits.single().totalMessageMatches)

        val metaDoc = ChatOrganization.fromConvMeta(ConvMeta("legacy", "Первый чат", 77L))
        assertEquals("legacy", metaDoc.id)
        assertEquals(0L, metaDoc.createdAt)
        assertEquals(77L, metaDoc.updatedAt)
        assertTrue(metaDoc.messages.isEmpty())
    }

    @Test
    fun adapterFromConversationJsonSupportsPartsAndLegacyFormat() {
        val partsJson = """
            {
              "id": "chat-parts",
              "title": "JSON чат",
              "createdAt": 10,
              "updatedAt": 20,
              "hasUser": true,
              "messages": [
                {"id": 0, "role": "AGENT", "ts": 0, "status": "DONE", "model": "", "parts": []},
                {"id": 1, "role": "USER", "ts": 11, "status": "DONE", "model": "",
                 "parts": [
                   {"type": "text", "text": "найди файл"},
                   {"type": "attachment", "path": "/x/a.pdf", "name": "a.pdf", "mime": "application/pdf", "size": 1}
                 ]},
                {"id": 2, "role": "AGENT", "ts": 12, "status": "DONE", "model": "m1",
                 "parts": [
                   {"type": "thinking", "text": "размышление"},
                   {"type": "tool", "title": "shell", "detail": "ls", "ok": true},
                   {"type": "text", "text": "Готово"}
                 ]}
              ]
            }
        """.trimIndent()
        val doc = ChatOrganization.fromConversationJson(partsJson).ok()
        assertEquals("chat-parts", doc.id)
        assertEquals("JSON чат", doc.title)
        assertEquals(10L, doc.createdAt)
        assertEquals(20L, doc.updatedAt)
        assertEquals(3, doc.messages.size)
        val user = doc.messages[1]
        assertEquals(ChatAuthor.USER, user.author)
        assertEquals(11L, user.createdAt)
        assertEquals("найди файл", user.text)
        assertEquals(listOf("a.pdf"), user.attachments)
        val agent = doc.messages[2]
        assertEquals("размышление", agent.thinking)
        assertEquals("Готово", agent.text)
        assertEquals("m1", agent.model)

        val legacyJson = """
            {
              "id": "legacy",
              "title": "",
              "messages": [
                {"id": 5, "role": "USER", "text": "старый текст", "thinking": "старая мысль", "cards": [{"t": "t", "d": "d"}]}
              ]
            }
        """.trimIndent()
        val legacy = ChatOrganization.fromConversationJson(legacyJson).ok()
        assertEquals("legacy", legacy.id)
        assertEquals(5L, legacy.messages.single().id)
        assertEquals("старый текст", legacy.messages.single().text)
        assertEquals("старая мысль", legacy.messages.single().thinking)

        val invalid = ChatOrganization.fromConversationJson("{oops").fail()
        assertEquals(ChatOrgErrorCode.INVALID_JSON, invalid.code)
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationJson("""{"title":"no id"}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationJson("""{"id":"x","messages":{}}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationJson(
                """{"id":"x","messages":[{"role":"USER","parts":[{"type":"text","text":5}]}]}""",
            ).fail().code,
        )
    }

    @Test
    fun adapterFromConversationsJsonAcceptsArrayAndWrappedObject() {
        val arrayJson = """[
            {"id":"one","title":"Первый","updatedAt":2,"messages":[{"id":1,"role":"USER","text":"привет"}]},
            {"id":"two","title":"Второй","updatedAt":3,"messages":[]}
        ]"""
        val docs = ChatOrganization.fromConversationsJson(arrayJson).ok()
        assertEquals(listOf("one", "two"), docs.map { it.id })
        assertEquals("привет", docs[0].messages.single().text)

        val wrapped = ChatOrganization.fromConversationsJson("""{"conversations":$arrayJson}""").ok()
        assertEquals(docs, wrapped)

        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationsJson("""{"conversations":{}}""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationsJson("""[{"title":"no id"}]""").fail().code,
        )
        assertEquals(
            ChatOrgErrorCode.INVALID_JSON,
            ChatOrganization.fromConversationsJson("not json").fail().code,
        )
    }

    @Test
    fun searchWorksOnAdapterOutputWithOrganizationState() {
        val conversation = Conversation(
            id = "chat-1",
            title = "Поиск по чатам",
            createdAt = 10L,
            updatedAt = 50L,
            messages = listOf(
                ChatMessage(
                    id = 1L,
                    role = ChatRole.USER,
                    parts = listOf(ChatPart.Text("Найди письмо в архиве")),
                    createdAt = 20L,
                ),
            ),
        )
        val docs = ChatOrganization.fromConversations(listOf(conversation))
        var state = ChatOrganization.createFolder(ChatOrgState(), "Почта", id = "mail").ok()
        state = ChatOrganization.moveToFolder(state, "chat-1", "mail").ok()
        state = ChatOrganization.pinChat(state, "chat-1").ok()
        val json = ChatOrganization.serialize(state).ok()
        val restored = ChatOrganization.deserialize(json).ok()

        val response = ChatOrganization.search(
            docs,
            restored,
            ChatSearchQuery(
                text = "письмо",
                filter = ChatFilter(folder = ChatFolderFilter.Folder("mail")),
            ),
        ).ok()
        val hit = response.hits.single()
        assertEquals("chat-1", hit.chatId)
        assertTrue(hit.pinned)
        assertTrue(hit.titleMatch == false)
        val snippet = hit.messageHits.single().snippet
        val range = snippet.highlights.single()
        assertEquals(
            "письмо",
            snippet.text.substring(range.start, range.end).lowercase(Locale.ROOT),
        )
    }
}
