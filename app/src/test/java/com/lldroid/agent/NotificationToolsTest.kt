package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationToolsTest {
    private class FakeOps(var granted: Boolean = true) : NotificationOps {
        var openResult = true
        var replyResult = true
        var dismissResult = true
        var throwOnOpen = false
        val opened = mutableListOf<String>()
        val replies = mutableListOf<Triple<String, Int, String>>()
        val dismissed = mutableListOf<String>()

        override fun permissionGranted(): Boolean = granted

        override fun open(key: String): Boolean {
            opened += key
            if (throwOnOpen) error("boom")
            return openResult
        }

        override fun reply(key: String, replyActionIndex: Int, text: String): Boolean {
            replies += Triple(key, replyActionIndex, text)
            return replyResult
        }

        override fun dismiss(key: String): Boolean {
            dismissed += key
            return dismissResult
        }
    }

    private fun notification(
        key: String = "k1",
        packageName: String = "com.example.chat",
        title: String = "Alice",
        text: String = "Hello",
        time: Long = 1_000L,
        ongoing: Boolean = false,
        canOpen: Boolean = true,
        canReply: Boolean = true,
        replyActionIndex: Int = 0,
    ) = AgentNotification(
        key = key,
        packageName = packageName,
        title = title,
        text = text,
        time = time,
        ongoing = ongoing,
        canOpen = canOpen,
        canReply = canReply,
        replyActionIndex = replyActionIndex,
        actions = listOf(
            NotificationAction(index = 0, title = "Reply", reply = canReply),
            NotificationAction(index = 1, title = "Open", reply = false),
        ),
    )

    @Test
    fun bufferIsRingAndReplacesSameKey() {
        val buffer = NotificationBuffer(capacity = 2)
        buffer.add(notification(key = "n1", title = "one"))
        buffer.add(notification(key = "n2", title = "two"))
        assertEquals(listOf("n2", "n1"), buffer.listNewestFirst().map { it.key })

        buffer.add(notification(key = "n3", title = "three"))
        assertEquals(listOf("n3", "n2"), buffer.listNewestFirst().map { it.key })
        assertNull(buffer.get("n1"))
        assertEquals(2, buffer.size())

        buffer.add(notification(key = "n2", title = "updated"))
        assertEquals(listOf("n2", "n3"), buffer.listNewestFirst().map { it.key })
        assertEquals("updated", buffer.get("n2")?.title)
        assertEquals(2, buffer.size())
        assertTrue(buffer.remove("n3"))
        assertFalse(buffer.remove("n3"))
    }

    @Test
    fun bufferEnforcesTitleAndTextLimits() {
        val buffer = NotificationBuffer(capacity = 5, maxTitleLength = 5, maxTextLength = 8)
        val saved = buffer.add(
            notification(key = "k", title = "abcdefgh", text = "0123456789"),
        )
        assertEquals("abcde", saved.title)
        assertEquals("01234567", saved.text)
    }

    @Test
    fun secretRedactorHidesOtpPasswordsAndTokens() {
        val cases = listOf(
            "Your verification code is 482913",
            "Код подтверждения: 482913",
            "Ваш код: 4829",
            "123456 is your verification code",
            "Password: hunter2",
            "Пароль: qwerty123",
            "Ваш пароль qwerty123",
            "Authorization: Bearer abcdefghij123456",
            "token=abcdef123456",
        )
        val secrets = listOf(
            "482913",
            "4829",
            "123456",
            "hunter2",
            "qwerty123",
            "abcdefghij123456",
            "abcdef123456",
        )
        for (raw in cases) {
            val redacted = SecretRedactor.redact(raw)
            assertTrue("not redacted: $raw -> $redacted", redacted.contains(SecretRedactor.MARKER))
            assertTrue("secret leaked: $raw -> $redacted", secrets.none { redacted.contains(it) })
            assertTrue(SecretRedactor.containsSecret(raw))
        }
        for (plain in listOf("Привет, как дела?", "Заказ №1234 доставлен", "Встреча в 15:30", "")) {
            assertEquals(plain, SecretRedactor.redact(plain))
            assertFalse(SecretRedactor.containsSecret(plain))
        }
    }

    @Test
    fun bufferRedactsTitleTextAndActionTitles() {
        val buffer = NotificationBuffer()
        val saved = buffer.add(
            notification(
                key = "otp",
                title = "OTP: 123456",
                text = "Код подтверждения: 654321",
            ).copy(
                actions = listOf(NotificationAction(0, "Код: 9999", reply = true)),
            ),
        )
        assertTrue(saved.redacted)
        assertFalse(saved.title.contains("123456"))
        assertFalse(saved.text.contains("654321"))
        assertFalse(saved.actions[0].title.contains("9999"))
        assertTrue(saved.title.contains(SecretRedactor.MARKER))
        assertTrue(saved.text.contains(SecretRedactor.MARKER))
        assertTrue(saved.actions[0].title.contains(SecretRedactor.MARKER))
    }

    @Test
    fun actionOnlySecretMarksNotificationRedacted() {
        val buffer = NotificationBuffer()
        val saved = buffer.add(
            notification(key = "action-secret", title = "Alice", text = "Hello").copy(
                actions = listOf(NotificationAction(0, "Code: 9999", reply = true)),
            ),
        )
        assertTrue(saved.redacted)
        assertTrue(saved.actions[0].title.contains(SecretRedactor.MARKER))
    }

    @Test
    fun listSupportsFiltersAndLimit() {
        val ops = FakeOps()
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "a", packageName = "com.chat", title = "Alice", text = "hi"))
        tools.onPosted(
            notification(
                key = "b",
                packageName = "com.mail",
                title = "Bank",
                text = "Payment",
                ongoing = true,
            ),
        )
        tools.onPosted(notification(key = "c", packageName = "com.chat", title = "Bob", text = "Code"))

        val all = tools.list() as NotificationToolResult.Ok
        assertEquals(listOf("c", "b", "a"), all.notifications.map { it.key })

        val chat = tools.list(packageName = "com.chat") as NotificationToolResult.Ok
        assertEquals(listOf("c", "a"), chat.notifications.map { it.key })

        val query = tools.list(query = "PAY") as NotificationToolResult.Ok
        assertEquals(listOf("b"), query.notifications.map { it.key })

        val ongoing = tools.list(ongoing = true) as NotificationToolResult.Ok
        assertEquals(listOf("b"), ongoing.notifications.map { it.key })

        val limited = tools.list(limit = 1) as NotificationToolResult.Ok
        assertEquals(listOf("c"), limited.notifications.map { it.key })

        val invalid = tools.list(limit = 0) as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_INVALID_PARAMS, invalid.error.code)
        assertFalse(invalid.error.retryable)
    }

    @Test
    fun permissionDeniedReturnsStructuredError() {
        val ops = FakeOps(granted = false)
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "a"))

        val listed = tools.list() as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_PERMISSION_DENIED, listed.error.code)
        assertTrue(listed.error.hint.contains("notification access", ignoreCase = true))
        assertFalse(listed.error.retryable)

        assertTrue(tools.open("a") is NotificationToolResult.Error)
        assertTrue(tools.reply("a", "hi") is NotificationToolResult.Error)
        assertTrue(tools.dismiss("a") is NotificationToolResult.Error)
        assertTrue(ops.opened.isEmpty())
        assertTrue(ops.replies.isEmpty())
        assertTrue(ops.dismissed.isEmpty())

        val json = JSONObject(tools.execute("notification_list"))
        assertFalse(json.getBoolean("ok"))
        val error = json.getJSONObject("error")
        assertEquals(NotificationTools.ERR_PERMISSION_DENIED, error.getString("code"))
        assertTrue(error.has("reason"))
        assertTrue(error.has("hint"))
        assertFalse(error.getBoolean("retryable"))
    }

    @Test
    fun openHandlesSuccessUnsupportedNotFoundAndFailure() {
        val ops = FakeOps()
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "openable", canOpen = true))
        tools.onPosted(notification(key = "noopen", canOpen = false))

        val ok = tools.open("openable") as NotificationToolResult.Ok
        assertEquals("openable", ok.notification?.key)
        assertEquals(listOf("openable"), ops.opened)

        val unsupported = tools.open("noopen") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_OPEN_NOT_SUPPORTED, unsupported.error.code)
        assertEquals(1, ops.opened.size)

        val missing = tools.open("missing") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_NOT_FOUND, missing.error.code)

        ops.openResult = false
        val failed = tools.open("openable") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_ACTION_FAILED, failed.error.code)
        assertTrue(failed.error.retryable)

        ops.throwOnOpen = true
        val thrown = tools.open("openable") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_ACTION_FAILED, thrown.error.code)
    }

    @Test
    fun replyValidatesTextAndSupport() {
        val ops = FakeOps()
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "replyable", canReply = true, replyActionIndex = 0))
        tools.onPosted(
            notification(key = "noreply", canReply = false, replyActionIndex = -1),
        )

        val ok = tools.reply("replyable", "  Привет  ") as NotificationToolResult.Ok
        assertEquals("replyable", ok.notification?.key)
        assertEquals(Triple("replyable", 0, "Привет"), ops.replies.single())

        val empty = tools.reply("replyable", "   ") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_REPLY_EMPTY, empty.error.code)

        val tooLong = tools.reply(
            "replyable",
            "x".repeat(NotificationTools.MAX_REPLY_LENGTH + 1),
        ) as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_INVALID_PARAMS, tooLong.error.code)

        val unsupported = tools.reply("noreply", "hi") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_REPLY_NOT_SUPPORTED, unsupported.error.code)

        val missing = tools.reply("missing", "hi") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_NOT_FOUND, missing.error.code)
        assertEquals(1, ops.replies.size)

        ops.replyResult = false
        val failed = tools.reply("replyable", "hi") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_ACTION_FAILED, failed.error.code)
    }

    @Test
    fun dismissRemovesOnlyAfterPlatformSuccess() {
        val ops = FakeOps()
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "dismissable"))

        ops.dismissResult = false
        val failed = tools.dismiss("dismissable") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_ACTION_FAILED, failed.error.code)
        assertNotNull(tools.buffer.get("dismissable"))

        ops.dismissResult = true
        val ok = tools.dismiss("dismissable") as NotificationToolResult.Ok
        assertEquals("dismissable", ok.notification?.key)
        assertEquals(listOf("dismissable", "dismissable"), ops.dismissed)
        assertNull(tools.buffer.get("dismissable"))

        val missing = tools.dismiss("dismissable") as NotificationToolResult.Error
        assertEquals(NotificationTools.ERR_NOT_FOUND, missing.error.code)
    }

    @Test
    fun executeSerializesNotificationsAndInvalidAction() {
        val ops = FakeOps()
        val tools = NotificationTools(ops)
        tools.onPosted(notification(key = "k1", title = "Alice", text = "Hi"))

        val listJson = JSONObject(tools.execute("notification_list", JSONObject()))
        assertTrue(listJson.getBoolean("ok"))
        val items = listJson.getJSONArray("notifications")
        assertEquals(1, items.length())
        val item = items.getJSONObject(0)
        assertEquals("k1", item.getString("key"))
        assertEquals("com.example.chat", item.getString("package"))
        assertEquals("Alice", item.getString("title"))
        assertTrue(item.getBoolean("can_open"))
        assertTrue(item.getBoolean("can_reply"))

        val unknown = JSONObject(tools.execute("nope"))
        assertFalse(unknown.getBoolean("ok"))
        assertEquals(
            NotificationTools.ERR_INVALID_PARAMS,
            unknown.getJSONObject("error").getString("code"),
        )
    }
}
