package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelephonyMediaToolsTest {
    private fun <T> TelephonyResult<T>.ok(): T = when (this) {
        is TelephonyResult.Success -> value
        is TelephonyResult.Failure ->
            throw AssertionError("Expected success, got ${error.code}: ${error.message}")
    }

    private fun <T> TelephonyResult<T>.err(): TelephonyError = when (this) {
        is TelephonyResult.Failure -> error
        is TelephonyResult.Success -> throw AssertionError("Expected failure, got $value")
    }

    private val allPermissions = AppPermission.values().toSet()

    private fun env(
        declared: Set<AppPermission> = allPermissions,
        granted: Set<AppPermission> = allPermissions,
        hasSmsHandler: Boolean = true,
        hasDialHandler: Boolean = true,
        hasCamera: Boolean = true,
        hasMic: Boolean = true,
    ) = CapabilityEnvironment(
        permissions = PermissionSnapshot(declared, granted),
        hasSmsHandler = hasSmsHandler,
        hasDialHandler = hasDialHandler,
        hasCameraHardware = hasCamera,
        hasMicrophone = hasMic,
    )

    // ---- Phone validation -------------------------------------------------

    @Test
    fun phoneNormalizesInternationalAndLocalNumbers() {
        val intl = PhoneNumbers.normalize("  +7 (999) 123-45-67 ").ok()
        assertEquals("+79991234567", intl.formatted)
        assertEquals("79991234567", intl.digits)
        assertTrue(intl.hasCountryCode)

        val local = PhoneNumbers.normalize("123-45.67").ok()
        assertEquals("1234567", local.formatted)
        assertFalse(local.hasCountryCode)

        val shortCode = PhoneNumbers.normalize("900").ok()
        assertEquals("900", shortCode.formatted)

        val maxDigits = PhoneNumbers.normalize("+123456789012345").ok()
        assertEquals(15, maxDigits.digits.length)
    }

    @Test
    fun phoneRejectsInvalidInputs() {
        assertEquals(
            TelephonyErrorCode.EMPTY_PHONE,
            PhoneNumbers.normalize("   ").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            PhoneNumbers.normalize("+7abc").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            PhoneNumbers.normalize("7+999").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            PhoneNumbers.normalize("++7999").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            PhoneNumbers.normalize("9*9#").err().code,
        )
        assertEquals(
            TelephonyErrorCode.PHONE_TOO_SHORT,
            PhoneNumbers.normalize("12").err().code,
        )
        assertEquals(
            TelephonyErrorCode.PHONE_TOO_SHORT,
            PhoneNumbers.normalize("+12345").err().code,
        )
        assertEquals(
            TelephonyErrorCode.PHONE_TOO_LONG,
            PhoneNumbers.normalize("+1234567890123456").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            PhoneNumbers.normalize("1".repeat(41)).err().code,
        )
    }

    // ---- SMS text and recipients -----------------------------------------

    @Test
    fun smsTextValidationAcceptsValidAndRejectsBad() {
        val text = "Hello,\n\tworld!\r\n"
        assertEquals(text, SmsValidator.validateText(text).ok())
        assertEquals("a".repeat(1600), SmsValidator.validateText("a".repeat(1600)).ok())

        assertEquals(
            TelephonyErrorCode.EMPTY_SMS_TEXT,
            SmsValidator.validateText("").err().code,
        )
        assertEquals(
            TelephonyErrorCode.EMPTY_SMS_TEXT,
            SmsValidator.validateText("   \n").err().code,
        )
        val tooLong = SmsValidator.validateText("a".repeat(1601)).err()
        assertEquals(TelephonyErrorCode.SMS_TEXT_TOO_LONG, tooLong.code)
        assertEquals("1601", tooLong.details["length"])
        val control = SmsValidator.validateText("hi\u0001there").err()
        assertEquals(TelephonyErrorCode.INVALID_SMS_TEXT, control.code)
        assertEquals("2", control.details["index"])
    }

    @Test
    fun smsRecipientsParsingAndLimits() {
        val parsed = SmsValidator.parseRecipients(" +79991234567, 12345;\n+442071838750 ")
            .ok()
        assertEquals(3, parsed.size)
        assertEquals("+79991234567", parsed[0].formatted)
        assertEquals("12345", parsed[1].formatted)
        assertEquals("+442071838750", parsed[2].formatted)

        assertEquals(
            TelephonyErrorCode.EMPTY_RECIPIENTS,
            SmsValidator.parseRecipients(" , ; ").err().code,
        )
        assertEquals(
            TelephonyErrorCode.TOO_MANY_RECIPIENTS,
            SmsValidator.parseRecipients((1..21).joinToString(",") { "900000$it" }).err().code,
        )
        val bad = SmsValidator.parseRecipients("+79991234567, bad").err()
        assertEquals(TelephonyErrorCode.INVALID_PHONE, bad.code)
        assertEquals("1", bad.details["index"])
    }

    // ---- Intent specs -----------------------------------------------------

    @Test
    fun smsSendSpecUsesSendToWithoutDangerousPermissions() {
        val spec = TelephonyIntents.smsSend("+7 (999) 123-45-67", "Привет").ok()
        assertEquals(TelephonyIntents.ACTION_SENDTO, spec.action)
        assertEquals("smsto:+79991234567", spec.dataUri)
        assertEquals("Привет", spec.extras[TelephonyIntents.EXTRA_SMS_BODY])
        assertTrue(spec.requiredPermissions.isEmpty())
        assertFalse(spec.dangerous)
        assertEquals("sms_send", spec.label)
    }

    @Test
    fun smsSendSpecPropagatesValidationErrors() {
        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            TelephonyIntents.smsSend("nope", "text").err().code,
        )
        assertEquals(
            TelephonyErrorCode.EMPTY_SMS_TEXT,
            TelephonyIntents.smsSend("+79991234567", "").err().code,
        )
    }

    @Test
    fun smsSendManyJoinsRecipientsAndEnforcesLimits() {
        val recipients = SmsValidator.parseRecipients("+79991234567, 12345").ok()
        val spec = TelephonyIntents.smsSendMany(recipients, "body").ok()
        assertEquals("smsto:+79991234567;12345", spec.dataUri)
        assertEquals("body", spec.extras[TelephonyIntents.EXTRA_SMS_BODY])
        assertTrue(spec.requiredPermissions.isEmpty())

        assertEquals(
            TelephonyErrorCode.EMPTY_RECIPIENTS,
            TelephonyIntents.smsSendMany(emptyList(), "body").err().code,
        )
        val tooMany = List(SmsValidator.MAX_RECIPIENTS + 1) {
            NormalizedPhone("+7999000$it", "7999000$it", true)
        }
        assertEquals(
            TelephonyErrorCode.TOO_MANY_RECIPIENTS,
            TelephonyIntents.smsSendMany(tooMany, "body").err().code,
        )
        assertEquals(
            TelephonyErrorCode.SMS_TEXT_TOO_LONG,
            TelephonyIntents.smsSendMany(recipients, "x".repeat(1601)).err().code,
        )
    }

    @Test
    fun smsInboxViewSpecRequiresReadSms() {
        val spec = TelephonyIntents.smsViewInbox()
        assertEquals(TelephonyIntents.ACTION_VIEW, spec.action)
        assertEquals("content://sms/inbox", spec.dataUri)
        assertEquals(setOf(AppPermission.READ_SMS), spec.requiredPermissions)
        assertFalse(spec.dangerous)
    }

    @Test
    fun dialSpecIsSafeAndPrefixed() {
        val spec = TelephonyIntents.dial("8 (800) 555-35-35").ok()
        assertEquals(TelephonyIntents.ACTION_DIAL, spec.action)
        assertEquals("tel:88005553535", spec.dataUri)
        assertTrue(spec.requiredPermissions.isEmpty())
        assertFalse(spec.dangerous)
        assertEquals("tel:88005553535", spec.dataUri)
        assertEquals(
            TelephonyErrorCode.EMPTY_PHONE,
            TelephonyIntents.dial(" ").err().code,
        )
    }

    @Test
    fun directCallBlockedByDefaultAndRequiresExplicitOptIn() {
        val blocked = TelephonyIntents.directCall("+79991234567").err()
        assertEquals(TelephonyErrorCode.CALL_ACTION_BLOCKED, blocked.code)
        assertNotNull(blocked.hint)

        val stillBlocked = TelephonyIntents.directCall("+79991234567", allowDirectCall = false)
            .err()
        assertEquals(TelephonyErrorCode.CALL_ACTION_BLOCKED, stillBlocked.code)

        val spec = TelephonyIntents.directCall("+79991234567", allowDirectCall = true).ok()
        assertEquals(TelephonyIntents.ACTION_CALL, spec.action)
        assertEquals("tel:+79991234567", spec.dataUri)
        assertEquals(setOf(AppPermission.CALL_PHONE), spec.requiredPermissions)
        assertTrue(spec.dangerous)

        assertEquals(
            TelephonyErrorCode.INVALID_PHONE,
            TelephonyIntents.directCall("bad", allowDirectCall = true).err().code,
        )
    }

    @Test
    fun appSettingsSpecValidatesPackageName() {
        val spec = TelephonyIntents.appDetailsSettings("com.lldroid.agent").ok()
        assertEquals(TelephonyIntents.ACTION_APPLICATION_DETAILS_SETTINGS, spec.action)
        assertEquals("package:com.lldroid.agent", spec.dataUri)
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            TelephonyIntents.appDetailsSettings("").err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            TelephonyIntents.appDetailsSettings("bad/pkg").err().code,
        )
    }

    // ---- Errors -----------------------------------------------------------

    @Test
    fun structuredErrorSerializesToJsonAndDisplay() {
        val error = TelephonyError(
            code = TelephonyErrorCode.INVALID_PHONE,
            message = "bad",
            hint = "fix it",
            details = mapOf("index" to "2"),
        )
        val json = error.toJson()
        assertEquals(false, json.getBoolean("ok"))
        assertEquals("INVALID_PHONE", json.getString("code"))
        assertEquals("bad", json.getString("message"))
        assertEquals("fix it", json.getString("hint"))
        assertEquals("2", json.getJSONObject("details").getString("index"))
        assertTrue(error.toDisplayString().contains("ERROR[INVALID_PHONE]: bad"))
        assertTrue(error.toDisplayString().contains("Hint: fix it"))
    }

    @Test
    fun resultHelpersReturnValueOrError() {
        val ok: TelephonyResult<Int> = TelephonyResult.Success(7)
        assertNull(ok.errorOrNull())
        assertEquals(7, ok.valueOrNull())
        val bad: TelephonyResult<Int> = TelephonyResult.Failure(
            TelephonyError(TelephonyErrorCode.NO_HANDLER, "none"),
        )
        assertNull(bad.valueOrNull())
        assertEquals(TelephonyErrorCode.NO_HANDLER, bad.errorOrNull()?.code)
    }

    // ---- Permissions matrix ----------------------------------------------

    @Test
    fun permissionSnapshotStatesAndMissingOrder() {
        val snapshot = PermissionSnapshot(
            declared = setOf(
                AppPermission.CAMERA,
                AppPermission.RECORD_AUDIO,
                AppPermission.SEND_SMS,
            ),
            granted = setOf(AppPermission.CAMERA, AppPermission.READ_SMS),
        )
        assertEquals(PermissionState.GRANTED, snapshot.state(AppPermission.CAMERA))
        assertEquals(PermissionState.NOT_GRANTED, snapshot.state(AppPermission.RECORD_AUDIO))
        assertEquals(PermissionState.NOT_GRANTED, snapshot.state(AppPermission.SEND_SMS))
        // granted, но не объявлен — считаем NOT_DECLARED (приоритет у манифеста)
        assertEquals(PermissionState.NOT_DECLARED, snapshot.state(AppPermission.READ_SMS))
        assertEquals(PermissionState.NOT_DECLARED, snapshot.state(AppPermission.CALL_PHONE))

        val missing = snapshot.missing(allPermissions)
        assertEquals(
            listOf(
                AppPermission.SEND_SMS,
                AppPermission.READ_SMS,
                AppPermission.CALL_PHONE,
                AppPermission.RECORD_AUDIO,
            ),
            missing,
        )
        assertNull(snapshot.missing(setOf(AppPermission.CAMERA)).firstOrNull())
    }

    @Test
    fun permissionsCheckAllReturnsStructuredFailures() {
        val full = env()
        assertTrue(Permissions.checkAll(full.permissions, emptySet()) is TelephonyResult.Success)
        assertTrue(
            Permissions.checkAll(full.permissions, setOf(AppPermission.CAMERA)) is
                TelephonyResult.Success,
        )

        val undeclared = PermissionSnapshot(
            declared = setOf(AppPermission.CAMERA),
            granted = setOf(AppPermission.CAMERA),
        )
        val err1 = Permissions.checkAll(
            undeclared,
            setOf(AppPermission.CAMERA, AppPermission.SEND_SMS),
        ).err()
        assertEquals(TelephonyErrorCode.PERMISSION_NOT_DECLARED, err1.code)
        assertEquals("send_sms", err1.details["undeclared"])
        assertEquals("send_sms", err1.details["missing"])

        val denied = PermissionSnapshot(
            declared = setOf(AppPermission.CAMERA, AppPermission.RECORD_AUDIO),
            granted = setOf(AppPermission.CAMERA),
        )
        val err2 = Permissions.checkAll(
            denied,
            setOf(AppPermission.CAMERA, AppPermission.RECORD_AUDIO),
        ).err()
        assertEquals(TelephonyErrorCode.PERMISSION_NOT_GRANTED, err2.code)
        assertEquals("record_audio", err2.details["denied"])
        assertEquals("", err2.details["undeclared"])

        // Необъявленное разрешение важнее невыданного.
        val mixed = PermissionSnapshot(
            declared = setOf(AppPermission.CAMERA),
            granted = emptySet(),
        )
        val err3 = Permissions.checkAll(
            mixed,
            setOf(AppPermission.CAMERA, AppPermission.CALL_PHONE),
        ).err()
        assertEquals(TelephonyErrorCode.PERMISSION_NOT_DECLARED, err3.code)
        assertEquals("call_phone,camera", err3.details["missing"])

        val spec = IntentSpec(
            action = TelephonyIntents.ACTION_CALL,
            dataUri = "tel:123",
            requiredPermissions = setOf(AppPermission.CALL_PHONE),
            dangerous = true,
        )
        assertEquals(
            TelephonyErrorCode.PERMISSION_NOT_DECLARED,
            Permissions.checkSpec(mixed, spec).err().code,
        )
    }

    @Test
    fun capabilityMatrixWhenAllGranted() {
        val statuses = Capabilities.evaluateAll(env())
        assertEquals(Capability.values().size, statuses.size)
        for ((capability, status) in statuses) {
            assertEquals(CapabilityState.READY, status.state)
            assertTrue(status.available)
            assertNull(status.error)
            assertTrue(status.missingPermissions.isEmpty())
            assertNotNull(status.note)
            assertEquals(capability, status.capability)
        }
        assertTrue(Capabilities.requiredPermissions(Capability.SMS_COMPOSE).isEmpty())
        assertEquals(
            setOf(AppPermission.READ_SMS),
            Capabilities.requiredPermissions(Capability.SMS_INBOX_VIEW),
        )
        assertEquals(
            setOf(AppPermission.SEND_SMS),
            Capabilities.requiredPermissions(Capability.SMS_DIRECT_SEND),
        )
        assertEquals(
            setOf(AppPermission.CALL_PHONE),
            Capabilities.requiredPermissions(Capability.PHONE_DIRECT_CALL),
        )
        assertEquals(
            setOf(AppPermission.CAMERA),
            Capabilities.requiredPermissions(Capability.PHOTO_CAPTURE),
        )
        assertEquals(
            setOf(AppPermission.RECORD_AUDIO),
            Capabilities.requiredPermissions(Capability.AUDIO_RECORD),
        )
    }

    @Test
    fun capabilityMatrixWithoutManifestDeclarations() {
        val statuses = Capabilities.evaluateAll(
            env(declared = emptySet(), granted = emptySet()),
        )
        assertEquals(CapabilityState.READY, statuses.getValue(Capability.SMS_COMPOSE).state)
        assertEquals(CapabilityState.READY, statuses.getValue(Capability.PHONE_DIAL).state)
        for (capability in listOf(
            Capability.SMS_INBOX_VIEW,
            Capability.SMS_DIRECT_SEND,
            Capability.PHONE_DIRECT_CALL,
            Capability.PHOTO_CAPTURE,
            Capability.AUDIO_RECORD,
        )) {
            val status = statuses.getValue(capability)
            assertEquals(CapabilityState.NOT_DECLARED, status.state)
            assertFalse(status.available)
            assertEquals(TelephonyErrorCode.PERMISSION_NOT_DECLARED, status.error?.code)
            assertEquals(1, status.missingPermissions.size)
        }
    }

    @Test
    fun capabilityMatrixDeclaredButNotGrantedNeedsPermission() {
        val declaredOnly = allPermissions
        val statuses = Capabilities.evaluateAll(
            env(declared = declaredOnly, granted = emptySet()),
        )
        assertEquals(CapabilityState.READY, statuses.getValue(Capability.SMS_COMPOSE).state)
        assertEquals(CapabilityState.READY, statuses.getValue(Capability.PHONE_DIAL).state)
        for (capability in listOf(
            Capability.SMS_INBOX_VIEW,
            Capability.SMS_DIRECT_SEND,
            Capability.PHONE_DIRECT_CALL,
            Capability.PHOTO_CAPTURE,
            Capability.AUDIO_RECORD,
        )) {
            val status = statuses.getValue(capability)
            assertEquals(CapabilityState.NEEDS_PERMISSION, status.state)
            assertEquals(TelephonyErrorCode.PERMISSION_NOT_GRANTED, status.error?.code)
            assertEquals(1, status.missingPermissions.size)
        }
    }

    @Test
    fun capabilityMatrixRespectsHandlersAndHardware() {
        val noHandlers = Capabilities.evaluateAll(
            env(hasSmsHandler = false, hasDialHandler = false, hasCamera = false, hasMic = false),
        )
        val smsCompose = noHandlers.getValue(Capability.SMS_COMPOSE)
        assertEquals(CapabilityState.UNAVAILABLE, smsCompose.state)
        assertEquals(TelephonyErrorCode.NO_HANDLER, smsCompose.error?.code)
        val dial = noHandlers.getValue(Capability.PHONE_DIAL)
        assertEquals(CapabilityState.UNAVAILABLE, dial.state)
        assertEquals(TelephonyErrorCode.NO_HANDLER, dial.error?.code)
        val directCall = noHandlers.getValue(Capability.PHONE_DIRECT_CALL)
        assertEquals(CapabilityState.UNAVAILABLE, directCall.state)
        assertEquals(TelephonyErrorCode.NO_HANDLER, directCall.error?.code)
        val photo = noHandlers.getValue(Capability.PHOTO_CAPTURE)
        assertEquals(CapabilityState.UNAVAILABLE, photo.state)
        assertEquals(TelephonyErrorCode.CAPABILITY_UNAVAILABLE, photo.error?.code)
        val audio = noHandlers.getValue(Capability.AUDIO_RECORD)
        assertEquals(CapabilityState.UNAVAILABLE, audio.state)
        assertEquals(TelephonyErrorCode.CAPABILITY_UNAVAILABLE, audio.error?.code)

        // Хардвар важнее разрешений: камера без железа недоступна даже с CAMERA.
        val status = Capabilities.evaluate(
            Capability.PHOTO_CAPTURE,
            env(hasCamera = false),
        )
        assertEquals(CapabilityState.UNAVAILABLE, status.state)
        assertEquals(TelephonyErrorCode.CAPABILITY_UNAVAILABLE, status.error?.code)
    }

    @Test
    fun capabilityStatusSerializesToJson() {
        val status = Capabilities.evaluate(Capability.SMS_COMPOSE, env())
        val json = status.toJson()
        assertEquals("SMS_COMPOSE", json.getString("capability"))
        assertEquals("READY", json.getString("state"))
        assertTrue(json.getBoolean("available"))
        assertEquals(0, json.getJSONArray("required").length())
        assertTrue(json.has("note"))
    }

    // ---- Media file policy ------------------------------------------------

    @Test
    fun captureFileNameGenerationAndValidation() {
        assertEquals("photo_1000.jpg", MediaFilePolicy.newFileName(MediaCaptureKind.PHOTO, 1000))
        assertEquals("audio_42.m4a", MediaFilePolicy.newFileName(MediaCaptureKind.AUDIO, 42))

        assertEquals(
            "photo_1000.jpg",
            MediaFilePolicy.validateFileName("photo_1000.jpg", MediaCaptureKind.PHOTO).ok(),
        )
        assertEquals(
            "clip.M4A",
            MediaFilePolicy.validateFileName("clip.M4A", MediaCaptureKind.AUDIO).ok(),
        )
        val custom = CaptureLimits(allowedPhotoExtensions = setOf("png"))
        assertEquals(
            "shot.png",
            MediaFilePolicy.validateFileName("shot.png", MediaCaptureKind.PHOTO, custom).ok(),
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_EXTENSION,
            MediaFilePolicy.validateFileName("shot.jpg", MediaCaptureKind.PHOTO, custom)
                .err().code,
        )
    }

    @Test
    fun captureFileNameRejectsTraversalAndBadExtensions() {
        for (badName in listOf("../x.jpg", "a/b.jpg", "a\\b.jpg", "..\\x.jpg")) {
            val err = MediaFilePolicy.validateFileName(badName, MediaCaptureKind.PHOTO).err()
            assertEquals(TelephonyErrorCode.PATH_NOT_ALLOWED, err.code)
        }
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_NAME,
            MediaFilePolicy.validateFileName("", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_NAME,
            MediaFilePolicy.validateFileName(".hidden.jpg", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_NAME,
            MediaFilePolicy.validateFileName("bad name.jpg", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_EXTENSION,
            MediaFilePolicy.validateFileName("photo", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_EXTENSION,
            MediaFilePolicy.validateFileName("matrix.exe", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_FILE_EXTENSION,
            MediaFilePolicy.validateFileName("clip.jpg", MediaCaptureKind.AUDIO).err().code,
        )
    }

    @Test
    fun resolvePathStaysInsideBaseDirectory() {
        assertEquals(
            "/data/app/files/captures/photos/photo_1.jpg",
            MediaFilePolicy.resolvePath(
                "/data/app/files/captures/photos/",
                "photo_1.jpg",
                MediaCaptureKind.PHOTO,
            ).ok(),
        )
        assertEquals(
            "/photo_1.jpg",
            MediaFilePolicy.resolvePath("/", "photo_1.jpg", MediaCaptureKind.PHOTO).ok(),
        )
        assertEquals(
            TelephonyErrorCode.PATH_NOT_ALLOWED,
            MediaFilePolicy.resolvePath(
                "/data/../etc",
                "photo_1.jpg",
                MediaCaptureKind.PHOTO,
            ).err().code,
        )
        assertEquals(
            TelephonyErrorCode.PATH_NOT_ALLOWED,
            MediaFilePolicy.resolvePath("  ", "photo_1.jpg", MediaCaptureKind.PHOTO).err().code,
        )
        assertEquals(
            TelephonyErrorCode.PATH_NOT_ALLOWED,
            MediaFilePolicy.resolvePath(
                "/data/files",
                "../photo.jpg",
                MediaCaptureKind.PHOTO,
            ).err().code,
        )
    }

    @Test
    fun validateCaptureEnforcesSizeAndDurationLimits() {
        val photo = MediaFilePolicy.validateCapture(
            "p.jpg",
            MediaCaptureKind.PHOTO,
            sizeBytes = 1024,
            durationMs = 9999,
        ).ok()
        assertEquals(1024L, photo.sizeBytes)
        assertNull(photo.durationMs)

        assertEquals(
            TelephonyErrorCode.EMPTY_CAPTURE,
            MediaFilePolicy.validateCapture("p.jpg", MediaCaptureKind.PHOTO, 0).err().code,
        )
        val tooBig = MediaFilePolicy.validateCapture(
            "p.jpg",
            MediaCaptureKind.PHOTO,
            CaptureLimits.Default.maxPhotoBytes + 1,
        ).err()
        assertEquals(TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED, tooBig.code)
        assertNotNull(tooBig.details["max_bytes"])

        val audio = MediaFilePolicy.validateCapture(
            "a.m4a",
            MediaCaptureKind.AUDIO,
            sizeBytes = 5000,
            durationMs = 1000,
        ).ok()
        assertEquals(1000L, audio.durationMs)

        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            MediaFilePolicy.validateCapture("a.m4a", MediaCaptureKind.AUDIO, 5000, null)
                .err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            MediaFilePolicy.validateCapture("a.m4a", MediaCaptureKind.AUDIO, 5000, -1)
                .err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            MediaFilePolicy.validateCapture("a.m4a", MediaCaptureKind.AUDIO, 5000, 499)
                .err().code,
        )
        assertEquals(
            TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
            MediaFilePolicy.validateCapture("a.m4a", MediaCaptureKind.AUDIO, 5000, 30_001)
                .err().code,
        )
        assertEquals(
            TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
            MediaFilePolicy.validateCapture(
                "a.m4a",
                MediaCaptureKind.AUDIO,
                CaptureLimits.Default.maxAudioBytes + 1,
                1000,
            ).err().code,
        )

        val tight = CaptureLimits(maxPhotoBytes = 100, maxAudioBytes = 100, maxStoredFiles = 2)
        assertEquals(
            TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
            MediaFilePolicy.validateCapture("p.jpg", MediaCaptureKind.PHOTO, 101, limits = tight)
                .err().code,
        )
    }

    @Test
    fun retentionLimitIsEnforced() {
        val limits = CaptureLimits(maxStoredFiles = 3)
        assertTrue(MediaFilePolicy.validateRetention(2, limits) is TelephonyResult.Success)
        val err = MediaFilePolicy.validateRetention(3, limits).err()
        assertEquals(TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED, err.code)
        assertEquals("3", err.details["existing"])
        assertEquals("3", err.details["max"])
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            MediaFilePolicy.validateRetention(-1, limits).err().code,
        )
    }

    // ---- Capture flow -----------------------------------------------------

    private fun readyEnv() = env()

    @Test
    fun capturePlanRequiresCapabilityAndValidArgs() {
        val photo = CaptureFlow.plan(
            id = "cap-1",
            kind = MediaCaptureKind.PHOTO,
            baseDir = "/data/files/captures",
            nowMillis = 1000,
            env = readyEnv(),
        ).ok()
        assertEquals("photo_1000.jpg", photo.fileName)
        assertEquals("/data/files/captures/photo_1000.jpg", photo.outputPath)
        assertNull(photo.maxDurationMs)

        val audio = CaptureFlow.plan(
            id = "cap-2",
            kind = MediaCaptureKind.AUDIO,
            baseDir = "/data/files/captures",
            nowMillis = 2000,
            env = readyEnv(),
            requestedDurationMs = 1500,
        ).ok()
        assertEquals("audio_2000.m4a", audio.fileName)
        assertEquals(1500L, audio.maxDurationMs)

        val defaultAudio = CaptureFlow.plan(
            id = "cap-3",
            kind = MediaCaptureKind.AUDIO,
            baseDir = "/data/files/captures",
            nowMillis = 3000,
            env = readyEnv(),
        ).ok()
        assertEquals(CaptureLimits.Default.maxAudioDurationMs, defaultAudio.maxDurationMs)

        assertEquals(
            TelephonyErrorCode.INVALID_CAPTURE_ID,
            CaptureFlow.plan("bad id!", MediaCaptureKind.PHOTO, "/tmp", 1, readyEnv())
                .err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            CaptureFlow.plan("cap-4", MediaCaptureKind.PHOTO, "/tmp", 1, readyEnv(),
                requestedDurationMs = 1000).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            CaptureFlow.plan("cap-5", MediaCaptureKind.PHOTO, "/tmp", -1, readyEnv())
                .err().code,
        )
        val noPerm = readyEnv().copy(
            permissions = PermissionSnapshot(declared = emptySet(), granted = emptySet()),
        )
        val permErr = CaptureFlow.plan(
            "cap-6",
            MediaCaptureKind.AUDIO,
            "/tmp",
            1,
            noPerm,
        ).err()
        assertEquals(TelephonyErrorCode.PERMISSION_NOT_DECLARED, permErr.code)
        assertEquals(
            TelephonyErrorCode.CAPABILITY_UNAVAILABLE,
            CaptureFlow.plan(
                "cap-7",
                MediaCaptureKind.PHOTO,
                "/tmp",
                1,
                readyEnv().copy(hasCameraHardware = false),
            ).err().code,
        )
        assertEquals(
            TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
            CaptureFlow.plan(
                "cap-8",
                MediaCaptureKind.PHOTO,
                "/tmp",
                1,
                readyEnv(),
                limits = CaptureLimits(maxStoredFiles = 2),
                existingFiles = 2,
            ).err().code,
        )
        assertEquals(
            TelephonyErrorCode.PATH_NOT_ALLOWED,
            CaptureFlow.plan("cap-9", MediaCaptureKind.PHOTO, "/tmp/../etc", 1, readyEnv())
                .err().code,
        )
    }

    @Test
    fun capturePlanValidatesRequestedAudioDuration() {
        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            CaptureFlow.plan(
                "cap-1",
                MediaCaptureKind.AUDIO,
                "/tmp",
                1,
                readyEnv(),
                requestedDurationMs = 499,
            ).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            CaptureFlow.plan(
                "cap-1",
                MediaCaptureKind.AUDIO,
                "/tmp",
                1,
                readyEnv(),
                requestedDurationMs = 30_001,
            ).err().code,
        )
        val ok = CaptureFlow.plan(
            "cap-1",
            MediaCaptureKind.AUDIO,
            "/tmp",
            1,
            readyEnv(),
            requestedDurationMs = 500,
        ).ok()
        assertEquals(500L, ok.maxDurationMs)
    }

    @Test
    fun captureFlowStartAndFinishEnforceDurationAndSize() {
        val plan = CaptureFlow.plan(
            id = "cap-1",
            kind = MediaCaptureKind.AUDIO,
            baseDir = "/data/files/captures",
            nowMillis = 1000,
            env = readyEnv(),
            requestedDurationMs = 2000,
        ).ok()
        val session = CaptureFlow.start(plan, nowMillis = 1100).ok()

        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            CaptureFlow.start(plan, nowMillis = 999).err().code,
        )
        assertEquals(
            TelephonyErrorCode.INVALID_ARGUMENT,
            CaptureFlow.finish(session, nowMillis = 1050, sizeBytes = 100).err().code,
        )
        val result = CaptureFlow.finish(session, nowMillis = 2600, sizeBytes = 5000).ok()
        assertEquals(1500L, result.elapsedMs)
        assertEquals(1500L, result.artifact.durationMs)
        assertEquals("audio_1000.m4a", result.artifact.fileName)
        assertEquals(MediaCaptureKind.AUDIO, result.artifact.kind)

        // Слишком короткая запись.
        val shortSession = CaptureFlow.start(plan, 1100).ok()
        assertEquals(
            TelephonyErrorCode.INVALID_DURATION,
            CaptureFlow.finish(shortSession, nowMillis = 1300, sizeBytes = 500).err().code,
        )
        // Превышен лимит плана (2 с), хотя глобальный лимит 30 с.
        val longSession = CaptureFlow.start(plan, 1100).ok()
        assertEquals(
            TelephonyErrorCode.CAPTURE_LIMIT_EXCEEDED,
            CaptureFlow.finish(longSession, nowMillis = 3200, sizeBytes = 500).err().code,
        )
        // Пустой файл.
        val emptySession = CaptureFlow.start(plan, 1100).ok()
        assertEquals(
            TelephonyErrorCode.EMPTY_CAPTURE,
            CaptureFlow.finish(emptySession, nowMillis = 2600, sizeBytes = 0).err().code,
        )
        // Фото: длительность не учитывается.
        val photoPlan = CaptureFlow.plan(
            "cap-p",
            MediaCaptureKind.PHOTO,
            "/tmp",
            10,
            readyEnv(),
        ).ok()
        val photoSession = CaptureFlow.start(photoPlan, 20).ok()
        val photoResult = CaptureFlow.finish(photoSession, nowMillis = 520, sizeBytes = 2048).ok()
        assertNull(photoResult.artifact.durationMs)
        assertEquals(500L, photoResult.elapsedMs)
    }

    @Test
    fun captureSessionExpiresAtPlannedLimit() {
        val plan = CaptureFlow.plan(
            "cap-1",
            MediaCaptureKind.AUDIO,
            "/tmp",
            100,
            readyEnv(),
            requestedDurationMs = 1000,
        ).ok()
        val session = CaptureFlow.start(plan, 200).ok()
        assertFalse(CaptureFlow.isExpired(session, 1199))
        assertTrue(CaptureFlow.isExpired(session, 1200))
        assertTrue(CaptureFlow.isExpired(session, 1500))

        val photoPlan = CaptureFlow.plan(
            "cap-p",
            MediaCaptureKind.PHOTO,
            "/tmp",
            100,
            readyEnv(),
        ).ok()
        val photoSession = CaptureFlow.start(photoPlan, 200).ok()
        assertFalse(CaptureFlow.isExpired(photoSession, 999_999))
    }

    // ---- Capture state ----------------------------------------------------

    @Test
    fun captureStateTracksPhasesAndRejectsBusy() {
        val plan = CaptureFlow.plan(
            "cap-1",
            MediaCaptureKind.AUDIO,
            "/tmp",
            100,
            readyEnv(),
            requestedDurationMs = 2000,
        ).ok()
        val session = CaptureFlow.start(plan, 200).ok()
        val result = CaptureFlow.finish(session, 1200, 1000).ok()

        val idle = CaptureState()
        assertFalse(idle.isBusy)
        assertEquals(CapturePhase.IDLE, idle.phase)

        val active = idle.begin(plan).ok()
        assertTrue(active.isBusy)
        assertEquals(CapturePhase.CAPTURING, active.phase)
        assertEquals(MediaCaptureKind.AUDIO, active.activeKind)
        assertEquals("cap-1", active.activeId)

        val busy = active.begin(plan).err()
        assertEquals(TelephonyErrorCode.CAPTURE_BUSY, busy.code)
        assertEquals("cap-1", busy.details["active_id"])
        assertEquals("audio", busy.details["active_kind"])

        val completeWrong = active.complete(
            session.copy(plan = plan.copy(id = "other")),
            result,
        ).err()
        assertEquals(TelephonyErrorCode.CAPTURE_NOT_ACTIVE, completeWrong.code)

        val completed = active.complete(session, result).ok()
        assertEquals(CapturePhase.COMPLETED, completed.phase)
        assertFalse(completed.isBusy)
        assertNull(completed.activeId)
        assertEquals(result.artifact, completed.lastArtifact)
        assertNull(completed.error)

        // После завершения можно начать новый захват.
        val again = completed.begin(plan).ok()
        assertEquals(CapturePhase.CAPTURING, again.phase)

        val failed = again.markFailed(
            TelephonyError(TelephonyErrorCode.INVALID_DURATION, "boom"),
        ).ok()
        assertEquals(CapturePhase.FAILED, failed.phase)
        assertEquals(TelephonyErrorCode.INVALID_DURATION, failed.error?.code)

        val cancelled = completed.begin(plan).ok().cancel().ok()
        assertEquals(CapturePhase.CANCELLED, cancelled.phase)
        assertNull(cancelled.error)
        assertEquals(result.artifact, cancelled.lastArtifact)

        assertEquals(
            TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
            idle.cancel().err().code,
        )
        assertEquals(
            TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
            idle.markFailed(TelephonyError(TelephonyErrorCode.NO_HANDLER, "x")).err().code,
        )
        assertEquals(
            TelephonyErrorCode.CAPTURE_NOT_ACTIVE,
            idle.complete(session, result).err().code,
        )
    }

    @Test
    fun captureStatusJsonExposesArtifactAndLimitsDefaults() {
        val limits = CaptureLimits.Default
        assertTrue(limits.maxPhotoBytes > 0)
        assertTrue(limits.maxAudioBytes > 0)
        assertTrue(limits.maxAudioDurationMs in 1..60_000)
        assertTrue(limits.minAudioDurationMs < limits.maxAudioDurationMs)
        assertTrue(limits.maxStoredFiles > 0)
        assertEquals(setOf("jpg", "jpeg", "png"), limits.allowedExtensions(MediaCaptureKind.PHOTO))
        assertTrue("m4a" in limits.allowedExtensions(MediaCaptureKind.AUDIO))
        assertEquals(limits.maxPhotoBytes, limits.maxBytes(MediaCaptureKind.PHOTO))
        assertEquals(limits.maxAudioBytes, limits.maxBytes(MediaCaptureKind.AUDIO))
    }
}
