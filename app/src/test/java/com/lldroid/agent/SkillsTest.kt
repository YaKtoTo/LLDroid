package com.lldroid.agent

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SkillsTest {
    private lateinit var root: File
    private lateinit var storage: FileSkillStorage
    private lateinit var repo: SkillsRepository

    @Before
    fun setUp() {
        root = Files.createTempDirectory("lldroid-skills-test").toFile()
        storage = FileSkillStorage(root)
        repo = SkillsRepository(storage)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    // ---- parsing / validation ----

    @Test
    fun parseMarkdownWithFrontMatter() {
        val md = """
            ---
            {
              "name": "pdf-tools",
              "description": "Extract text from PDF files",
              "version": "1.2.3",
              "triggers": ["pdf", "PDF", " extract"],
              "when_to_use": "Use when the user shares a PDF document."
            }
            ---
            # PDF tools

            1. Run `pdftotext`.
        """.trimIndent()
        val parsed = SkillParser.parseMarkdown(md)
        val skill = parsed.skill
        assertNotNull(skill)
        assertTrue(parsed.ok)
        assertEquals("pdf-tools", skill!!.name)
        assertEquals("Extract text from PDF files", skill.description)
        assertEquals("1.2.3", skill.version)
        assertEquals(listOf("pdf", "extract"), skill.triggers)
        assertEquals("Use when the user shares a PDF document.", skill.whenToUse)
        assertTrue(skill.instructions.startsWith("# PDF tools"))
        assertTrue(skill.instructions.contains("pdftotext"))
        assertTrue(skill.resources.isEmpty())
    }

    @Test
    fun parseMarkdownHandlesBomCrlfAndUnicode() {
        val json =
            "{\"name\":\"notes\",\"description\":\"Заметки \\\"кавычки\\\" \\\\ слэш\",\"version\":\"1.0.0\"}"
        val md = "\uFEFF---\r\n$json\r\n---\r\nТело инструкции"
        val parsed = SkillParser.parseMarkdown(md)
        val skill = parsed.skill
        assertNotNull(skill)
        assertTrue(parsed.ok)
        assertEquals("Заметки \"кавычки\" \\ слэш", skill!!.description)
        assertEquals("Тело инструкции", skill.instructions)
    }

    @Test
    fun parseMarkdownRejectsMissingOrBrokenFrontMatter() {
        assertEquals("INVALID_MANIFEST", SkillParser.parseMarkdown("# just text").error?.code)
        assertEquals(
            "INVALID_MANIFEST",
            SkillParser.parseMarkdown("---\n{\"name\": }\n---\nbody").error?.code,
        )
        assertEquals(
            "INVALID_MANIFEST",
            SkillParser.parseMarkdown("---\n{\"name\":\"a\",\"description\":\"d\"}\n---\n").error?.code,
        )
        assertEquals(
            "INVALID_MANIFEST",
            SkillParser.parseMarkdown("---\n[1,2]\n---\nbody").error?.code,
        )
        assertNull(SkillParser.splitFrontMatter("no matter"))
        assertNull(SkillParser.splitFrontMatter("---\n{}\nbody"))
    }

    @Test
    fun parseManifestValidatesFields() {
        assertCode("INVALID_MANIFEST", SkillParser.parseManifest("{\"description\":\"d\"}", "body"))
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"Bad Name\",\"description\":\"d\"}", "body"),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"../evil\",\"description\":\"d\"}", "body"),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"ok\"}", "body"),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"ok\",\"description\":\"  \"}", "body"),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"ok\",\"description\":\"d\"}", "   "),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest(
                "{\"name\":\"ok\",\"description\":\"d\",\"triggers\":\"pdf\"}",
                "body",
            ),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest(
                "{\"name\":\"ok\",\"description\":\"d\",\"version\":\"bad version!\"}",
                "body",
            ),
        )
        assertCode(
            "LIMIT_EXCEEDED",
            SkillParser.parseManifest(
                "{\"name\":\"ok\",\"description\":\"d\"}",
                "x".repeat(SkillLimits.MAX_BODY_CHARS + 1),
            ),
        )
        assertCode(
            "LIMIT_EXCEEDED",
            SkillParser.parseManifest(
                "{\"name\":\"ok\",\"description\":\"${"d".repeat(SkillLimits.MAX_DESCRIPTION + 1)}\"}",
                "body",
            ),
        )
        assertCode(
            "LIMIT_EXCEEDED",
            // Large manifest itself is rejected before JSON parsing.
            SkillParser.parseManifest(" ".repeat(SkillLimits.MAX_MANIFEST_BYTES + 1), "body"),
        )
        assertCode(
            "INVALID_MANIFEST",
            SkillParser.parseManifest("{\"name\":\"ok\",\"description\":\"d\",\"triggers\":[1]}", "body"),
        )
        assertCode(
            "LIMIT_EXCEEDED",
            SkillParser.parseManifest(
                "{\"name\":\"ok\",\"description\":\"d\",\"triggers\":[" +
                    (0 until SkillLimits.MAX_TRIGGERS + 1).joinToString(",") { "\"t$it\"" } + "]}",
                "body",
            ),
        )
    }

    @Test
    fun parseManifestChecksDeclaredFiles() {
        val json = "{\"name\":\"ok\",\"description\":\"d\",\"files\":[\"scripts/a.sh\"]}"
        val good = SkillParser.parseManifest(json, "body", setOf("scripts/a.sh", "extra.txt"))
        assertEquals(listOf("scripts/a.sh"), good.skill!!.resources)
        val missing = SkillParser.parseManifest(json, "body", setOf("other.txt"))
        assertEquals("INVALID_MANIFEST", missing.error?.code)
        assertTrue(missing.error!!.reason.contains("scripts/a.sh"))

        val unsafe = SkillParser.parseManifest(
            "{\"name\":\"ok\",\"description\":\"d\",\"files\":[\"../secret\"]}",
            "body",
            emptySet(),
        )
        assertEquals("UNSAFE_PATH", unsafe.error?.code)
    }

    @Test
    fun manifestJsonRoundTripEscapesSpecialCharacters() {
        val original = Skill(
            name = "quote-test",
            description = "Uses \"quotes\", \\backslashes\\ and\nnewlines",
            version = "2.0.0-beta+1",
            triggers = listOf("a\"b", "c\\d"),
            whenToUse = "Line1\nLine2",
            instructions = "Body with \"quotes\" and \\ slashes\nand юникод",
            resources = listOf("scripts/run.sh"),
        )
        val json = SkillParser.manifestJson(original)
        val otherSet = mapOf("scripts/run.sh" to "echo ok".toByteArray())
        val parsed = SkillParser.parseManifest(json, original.instructions, otherSet.keys)
        assertTrue(parsed.ok)
        val skill = parsed.skill!!
        assertEquals(original.name, skill.name)
        assertEquals("Uses \"quotes\", \\backslashes\\ and newlines", skill.description)
        assertEquals(original.version, skill.version)
        assertEquals(original.triggers, skill.triggers)
        assertEquals(original.whenToUse, skill.whenToUse)
        assertEquals(original.instructions, skill.instructions)
        assertEquals(original.resources, skill.resources)
    }

    // ---- path safety ----

    @Test
    fun sanitizeRelativeRejectsDangerousPaths() {
        assertEquals("scripts/run.sh", SkillPaths.sanitizeRelative("scripts\\run.sh"))
        assertNull(SkillPaths.sanitizeRelative("./notes/a.txt"))
        assertNull(SkillPaths.sanitizeRelative("../evil.txt"))
        assertNull(SkillPaths.sanitizeRelative("a/../../evil.txt"))
        assertNull(SkillPaths.sanitizeRelative("/etc/passwd"))
        assertNull(SkillPaths.sanitizeRelative("\\windows\\system32"))
        assertNull(SkillPaths.sanitizeRelative("C:\\evil.txt"))
        assertNull(SkillPaths.sanitizeRelative("C:evil.txt"))
        assertNull(SkillPaths.sanitizeRelative("a//b.txt"))
        assertNull(SkillPaths.sanitizeRelative(".hidden/file"))
        assertNull(SkillPaths.sanitizeRelative("dir/.env"))
        assertNull(SkillPaths.sanitizeRelative("a\u0000b"))
        assertNull(SkillPaths.sanitizeRelative(""))
        assertNull(SkillPaths.sanitizeRelative("a?b"))
        assertNull(SkillPaths.sanitizeRelative("~/.ssh/id_rsa"))
    }

    @Test
    fun resolveSafeStaysInsideRoot() {
        val rootDir = File(root, "sandbox").apply { mkdirs() }
        val ok = SkillPaths.resolveSafe(rootDir, "sub/file.txt")
        assertNotNull(ok)
        assertTrue(ok!!.canonicalPath.startsWith(rootDir.canonicalPath))
        assertNull(SkillPaths.resolveSafe(rootDir, "../outside.txt"))
        assertNull(SkillPaths.resolveSafe(rootDir, "sub/../../outside.txt"))
        assertNull(SkillPaths.resolveSafe(rootDir, "/abs.txt"))
    }

    // ---- storage / repository ----

    @Test
    fun addListGetSearchAndDelete() {
        val pdf = Skill(
            name = "pdf-tools",
            description = "Extract text and tables from PDF documents",
            version = "1.0.0",
            triggers = listOf("pdf", "document"),
            whenToUse = "When the user shares a PDF file",
            instructions = "Use pdftotext.",
            resources = listOf("scripts/extract.sh"),
        )
        val git = Skill(
            name = "git-helper",
            description = "Guide for everyday git operations",
            version = "0.9.0",
            triggers = listOf("git", "commit"),
            instructions = "Check git status first.",
        )
        val r1 = repo.add(pdf, mapOf("scripts/extract.sh" to "#!/bin/sh\necho hi".toByteArray()))
        val r2 = repo.add(git)
        assertTrue(r1.skill != null && r1.ok)
        assertTrue(r2.ok)

        // Files are persisted in filesDir-style layout.
        assertTrue(File(root, "pdf-tools/skill.json").isFile)
        assertTrue(File(root, "pdf-tools/SKILL.md").isFile)
        assertTrue(File(root, "pdf-tools/files/scripts/extract.sh").isFile)

        val list = repo.list()
        assertEquals(listOf("git-helper", "pdf-tools"), list.map { it.name })
        assertEquals(listOf("scripts/extract.sh"), repo.get("pdf-tools")!!.resources)
        assertNull(repo.get("missing"))
        assertNull(repo.get(".."))

        assertEquals(listOf("pdf-tools"), repo.search("pdf").map { it.name })
        assertEquals(listOf("pdf-tools"), repo.search("document").map { it.name })
        assertEquals(listOf("git-helper"), repo.search("commit").map { it.name })
        assertEquals(listOf("git-helper"), repo.search("GIT").map { it.name })
        assertEquals(listOf("git-helper", "pdf-tools"), repo.search("  ").map { it.name })

        assertTrue(repo.delete("GIT-HELPER"))
        assertFalse(repo.delete("git-helper"))
        assertFalse(File(root, "git-helper").exists())
        assertEquals(listOf("pdf-tools"), repo.list().map { it.name })
    }

    @Test
    fun addRejectsUnsafePathsLimitsAndDuplicates() {
        val base = Skill(name = "alpha", description = "d", instructions = "body")

        val unsafe = repo.add(base, mapOf("../evil.txt" to "x".toByteArray()))
        assertEquals("UNSAFE_PATH", unsafe.error?.code)
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertTrue(repo.list().isEmpty())

        val big = repo.add(
            base.copy(name = "big"),
            mapOf("blob.bin" to ByteArray(SkillLimits.MAX_RESOURCE_BYTES + 1)),
        )
        assertEquals("LIMIT_EXCEEDED", big.error?.code)

        val tooBig = repo.add(base.copy(name = "long", instructions = "x".repeat(SkillLimits.MAX_BODY_CHARS + 1)))
        assertEquals("LIMIT_EXCEEDED", tooBig.error?.code)

        val missingResource = repo.add(base.copy(resources = listOf("scripts/none.sh")))
        assertEquals("INVALID_MANIFEST", missingResource.error?.code)

        val first = repo.add(base)
        assertTrue(first.ok)
        val duplicate = repo.add(base.copy(description = "other"))
        assertEquals("ALREADY_EXISTS", duplicate.error?.code)
        assertEquals("d", repo.get("alpha")!!.description)

        val replaced = repo.add(
            base.copy(description = "updated", resources = listOf("b.txt")),
            mapOf("b.txt" to "new".toByteArray()),
            overwrite = true,
        )
        assertTrue(replaced.ok)
        assertEquals("updated", repo.get("alpha")!!.description)
        assertEquals(listOf("b.txt"), repo.get("alpha")!!.resources)
        assertEquals(listOf("b.txt"), storage.listFiles("alpha"))

        val limitedRepo = SkillsRepository(storage, maxSkills = 1)
        val second = limitedRepo.add(Skill(name = "beta", description = "d", instructions = "body"))
        assertEquals("LIMIT_EXCEEDED", second.error?.code)
    }

    @Test
    fun overwriteRemovesStaleResources() {
        val first = repo.add(
            Skill(name = "alpha", description = "d", instructions = "body"),
            mapOf("old.txt" to "old".toByteArray()),
        )
        assertTrue(first.ok)
        assertTrue(File(root, "alpha/files/old.txt").isFile)

        val second = repo.add(
            Skill(name = "alpha", description = "d", instructions = "body"),
            mapOf("new.txt" to "new".toByteArray()),
            overwrite = true,
        )
        assertTrue(second.ok)
        assertFalse(File(root, "alpha/files/old.txt").exists())
        assertTrue(File(root, "alpha/files/new.txt").isFile)
        assertEquals(listOf("new.txt"), repo.get("alpha")!!.resources)
    }

    @Test
    fun scanReportsInvalidPackagesAndIgnoresTempDirs() {
        repo.add(Skill(name = "good", description = "d", instructions = "body"))
        File(root, ".tmp-good-123").mkdirs()
        File(root, "broken").mkdirs()
        File(root, "broken/skill.json").writeText("{not json")
        File(root, "broken/SKILL.md").writeText("body")
        File(root, "mismatch").mkdirs()
        File(root, "mismatch/skill.json").writeText(
            "{\"name\":\"other\",\"description\":\"d\"}",
        )
        File(root, "mismatch/SKILL.md").writeText("body")

        val scan = repo.scan()
        assertEquals(listOf("good"), scan.skills.map { it.name })
        assertEquals(setOf("broken", "mismatch"), scan.errors.map { it.name }.toSet())
        assertEquals("INVALID_MANIFEST", scan.errors.first { it.name == "broken" }.error.code)
        assertTrue(scan.errors.first { it.name == "mismatch" }.error.reason.contains("does not match"))
    }

    // ---- index for system prompt ----

    @Test
    fun indexIsCompactAndRespectsMaxChars() {
        assertTrue(repo.index().isEmpty())
        repo.add(
            Skill(
                name = "pdf-tools",
                description = "Extract text and tables from PDF documents. " + "Long text ".repeat(10),
                version = "1.1.0",
                triggers = listOf("pdf", "document"),
                whenToUse = "When the user shares a PDF",
                instructions = "body",
            ),
        )
        repo.add(Skill(name = "git-helper", description = "Git operations", instructions = "body"))

        val index = repo.index()
        assertTrue(index.contains("pdf-tools v1.1.0"))
        assertTrue(index.contains("Extract text and tables"))
        assertTrue(index.contains("triggers: pdf, document"))
        assertTrue(index.contains("when: When the user shares a PDF"))
        assertTrue(index.contains("git-helper v1.0.0"))
        assertTrue("description is compacted", index.indexOf("pdf-tools").let { it >= 0 })
        val pdfLine = index.lines().first { it.contains("pdf-tools") }
        assertTrue(pdfLine.length <= SkillLimits.MAX_INDEX_LINE)

        val tiny = repo.index(maxChars = 40)
        assertTrue(tiny.length <= 40)

        val limited = repo.index(maxChars = 300)
        assertTrue(limited.length <= 300)
        assertTrue(limited.contains("pdf-tools"))
        assertFalse(limited.contains("git-helper"))

        val forTask = repo.indexForTask("please summarize this PDF")
        val lines = forTask.lines()
        assertTrue(lines[1].contains("pdf-tools"))
        assertTrue(lines[2].contains("git-helper"))
    }

    // ---- import: markdown / json / file ----

    @Test
    fun importSingleMarkdownAndJsonPackages() {
        val md = """
            ---
            {"name":"hello","description":"Says hello","version":"1.0.0"}
            ---
            Say hello to the user.
        """.trimIndent()
        val mdResult = repo.importPackage(md.toByteArray(), "SKILL.md")
        assertTrue(mdResult.ok)
        assertEquals("Says hello", repo.get("hello")!!.description)
        assertEquals("Say hello to the user.", repo.get("hello")!!.instructions)

        val json = "{\"name\":\"json-only\",\"description\":\"From JSON\",\"instructions\":\"Do the thing.\"}"
        val jsonResult = repo.importPackage(json.toByteArray(), "skill.json")
        assertTrue(jsonResult.ok)
        assertEquals("Do the thing.", repo.get("json-only")!!.instructions)

        val missingBody = repo.importPackage(
            "{\"name\":\"nobody\",\"description\":\"No body\"}".toByteArray(),
            "skill.json",
        )
        assertEquals("INVALID_MANIFEST", missingBody.error?.code)
        assertNull(repo.get("nobody"))

        val badZip = repo.importPackage("not a zip".toByteArray(), "skill.zip")
        assertEquals("UNSUPPORTED_FORMAT", badZip.error?.code)

        assertEquals("INVALID_MANIFEST", repo.importPackage(ByteArray(0), "SKILL.md").error?.code)
    }

    @Test
    fun importFromFileReadsMarkdownAndChecksSize() {
        val file = File(root, "hello.md")
        file.writeText(
            "---\n{\"name\":\"file-skill\",\"description\":\"From file\"}\n---\nBody from file",
        )
        val result = repo.importFromFile(file)
        assertTrue(result.ok)
        assertEquals("Body from file", repo.get("file-skill")!!.instructions)

        val missing = repo.importFromFile(File(root, "absent.md"))
        assertEquals("NOT_FOUND", missing.error?.code)
    }

    // ---- import: zip ----

    @Test
    fun importZipRootWithResources() {
        val zip = zipOf(
            "SKILL.md" to (
                "---\n{\"name\":\"zip-skill\",\"description\":\"Zip package\",\"triggers\":[\"zip\"]}\n" +
                    "---\nUse the script."
                ).toByteArray(),
            "scripts/run.sh" to "#!/bin/sh\necho hi\n".toByteArray(),
            "docs/notes.txt" to "note".toByteArray(),
            "__MACOSX/._SKILL.md" to "junk".toByteArray(),
            ".DS_Store" to "junk".toByteArray(),
        )
        val result = repo.importPackage(zip, "zip-skill.zip")
        assertTrue(result.error?.reason ?: "", result.ok)
        val skill = repo.get("zip-skill")!!
        assertEquals("Zip package", skill.description)
        assertEquals("Use the script.", skill.instructions)
        assertEquals(listOf("docs/notes.txt", "scripts/run.sh"), skill.resources)
        assertEquals("note", File(root, "zip-skill/files/docs/notes.txt").readText())
        assertEquals("#!/bin/sh\necho hi\n", File(root, "zip-skill/files/scripts/run.sh").readText())
    }

    @Test
    fun importZipNestedFolderAndJsonManifest() {
        val nested = zipOf(
            "pack/SKILL.md" to (
                "---\n{\"name\":\"nested\",\"description\":\"Nested folder\"}\n---\nNested body"
                ).toByteArray(),
            "pack/a/b.txt" to "nested resource".toByteArray(),
        )
        val nestedResult = repo.importPackage(nested, "nested.zip")
        assertTrue(nestedResult.error?.reason ?: "", nestedResult.ok)
        assertEquals(listOf("a/b.txt"), repo.get("nested")!!.resources)

        val withManifest = zipOf(
            "SKILL.md" to "Plain markdown body without front matter".toByteArray(),
            "skill.json" to (
                "{\"name\":\"manifest-skill\",\"description\":\"Manifest + MD\"," +
                    "\"whenToUse\":\"Always\",\"files\":[\"templates/t.txt\"]}"
                ).toByteArray(),
            "templates/t.txt" to "template".toByteArray(),
            "unused.txt" to "ignored".toByteArray(),
        )
        val manifestResult = repo.importPackage(withManifest, "manifest.zip")
        assertTrue(manifestResult.error?.reason ?: "", manifestResult.ok)
        val skill = repo.get("manifest-skill")!!
        assertEquals("Plain markdown body without front matter", skill.instructions)
        assertEquals("Always", skill.whenToUse)
        assertEquals(listOf("templates/t.txt"), skill.resources)
        assertEquals(listOf("templates/t.txt"), storage.listFiles("manifest-skill"))

        val missingDeclared = zipOf(
            "SKILL.md" to "Body".toByteArray(),
            "skill.json" to (
                "{\"name\":\"broken\",\"description\":\"d\",\"files\":[\"missing.txt\"]}"
                ).toByteArray(),
        )
        val brokenResult = repo.importPackage(missingDeclared, "broken.zip")
        assertEquals("INVALID_MANIFEST", brokenResult.error?.code)

        val mixedRoots = zipOf(
            "a/skill.json" to "{\"name\":\"mixed\",\"description\":\"d\"}".toByteArray(),
            "b/SKILL.md" to "body".toByteArray(),
        )
        assertEquals("INVALID_MANIFEST", repo.importPackage(mixedRoots, "mixed.zip").error?.code)

        val outside = zipOf(
            "pack/SKILL.md" to (
                "---\n{\"name\":\"outside\",\"description\":\"d\"}\n---\nbody"
                ).toByteArray(),
            "other.txt" to "x".toByteArray(),
        )
        assertEquals("INVALID_MANIFEST", repo.importPackage(outside, "outside.zip").error?.code)

        val emptyZip = zipOf()
        assertEquals("INVALID_MANIFEST", repo.importPackage(emptyZip, "empty.zip").error?.code)
    }

    @Test
    fun importZipRejectsZipSlipAndUnsafeNames() {
        val attacks = listOf(
            "../evil.txt",
            "pack/../../evil.txt",
            "/etc/passwd",
            "..\\evil.txt",
            "C:\\evil.txt",
            "pack/.hidden",
        )
        for (badName in attacks) {
            val zip = zipOf(
                "SKILL.md" to (
                    "---\n{\"name\":\"slip\",\"description\":\"d\"}\n---\nbody"
                    ).toByteArray(),
                badName to "pwned".toByteArray(),
            )
            val result = repo.importPackage(zip, "attack.zip")
            assertEquals("entry $badName", "UNSAFE_PATH", result.error?.code)
        }
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertFalse(File(root, "evil.txt").exists())
    }

    @Test
    fun importZipEnforcesEntryAndSizeLimits() {
        val tooMany = LinkedHashMap<String, ByteArray>()
        tooMany["SKILL.md"] = (
            "---\n{\"name\":\"many\",\"description\":\"d\"}\n---\nbody"
            ).toByteArray()
        for (i in 0 until SkillLimits.MAX_PACKAGE_ENTRIES) {
            tooMany["f$i.txt"] = "x".toByteArray()
        }
        val manyResult = repo.importPackage(zipOfMap(tooMany), "many.zip")
        assertEquals("LIMIT_EXCEEDED", manyResult.error?.code)

        val huge = zipOf(
            "SKILL.md" to (
                "---\n{\"name\":\"bomb\",\"description\":\"d\"}\n---\nbody"
                ).toByteArray(),
            "big.bin" to ByteArray(SkillLimits.MAX_RESOURCE_BYTES + 1),
        )
        val hugeResult = repo.importPackage(huge, "bomb.zip")
        assertEquals("LIMIT_EXCEEDED", hugeResult.error?.code)
        assertTrue(repo.list().isEmpty())
    }

    // ---- import: URL ----

    @Test
    fun urlPolicyValidatesSchemeAndHosts() {
        assertNull(SkillUrlPolicy.validate("https://example.com/skill.zip"))
        assertEquals("INVALID_PARAMS", SkillUrlPolicy.validate("ftp://example.com/skill.zip")?.code)
        assertEquals("INVALID_PARAMS", SkillUrlPolicy.validate("file:///etc/passwd")?.code)
        assertEquals("INVALID_PARAMS", SkillUrlPolicy.validate("not a url")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://localhost:8080/s.zip")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://127.0.0.1/s.zip")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://192.168.1.5/s.zip")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://10.0.0.2/s.zip")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://172.20.1.1/s.zip")?.code)
        assertEquals("URL_BLOCKED", SkillUrlPolicy.validate("http://[::1]/s.zip")?.code)
        assertNull(SkillUrlPolicy.validate("http://127.0.0.1/s.zip", allowPrivateHosts = true))
        assertEquals(
            "LIMIT_EXCEEDED",
            SkillUrlPolicy.validate("https://example.com/" + "a".repeat(SkillLimits.MAX_URL_LENGTH))
                ?.code,
        )
    }

    @Test
    fun importFromUrlUsesDownloaderAndHandlesErrors() {
        val zip = zipOf(
            "SKILL.md" to (
                "---\n{\"name\":\"remote\",\"description\":\"Downloaded\"}\n---\nRemote body"
                ).toByteArray(),
            "r.txt" to "res".toByteArray(),
        )
        var requestedLimit = 0
        val downloader = SkillDownloader { url, maxBytes ->
            assertEquals("https://example.com/remote.zip", url)
            requestedLimit = maxBytes
            zip
        }
        val result = repo.importFromUrl("https://example.com/remote.zip", downloader)
        assertTrue(result.error?.reason ?: "", result.ok)
        assertEquals(SkillLimits.MAX_PACKAGE_BYTES, requestedLimit)
        assertEquals("Remote body", repo.get("remote")!!.instructions)

        val blockedCall = SkillDownloader { _, _ -> throw AssertionError("must not be called") }
        val blocked = repo.importFromUrl("http://localhost/x.zip", blockedCall)
        assertEquals("URL_BLOCKED", blocked.error?.code)

        val tooBig = repo.importFromUrl(
            "https://example.com/big.zip",
            SkillDownloader { _, _ -> throw SkillLimitException("too large") },
        )
        assertEquals("LIMIT_EXCEEDED", tooBig.error?.code)

        val ioFail = repo.importFromUrl(
            "https://example.com/fail.zip",
            SkillDownloader { _, _ -> throw IOException("offline") },
        )
        assertEquals("IO_ERROR", ioFail.error?.code)
        assertTrue(ioFail.error!!.retryable)
    }

    // ---- skill tool ----

    @Test
    fun toolCallReturnsContentWithStructuredErrorsAndLimit() {
        val missingName = repo.toolCall(null)
        assertFalse(missingName.ok)
        assertEquals("INVALID_PARAMS", parseErrorCode(missingName.json))

        val body = "A".repeat(300) + "\nB"
        assertTrue(repo.add(Skill(name = "alpha", description = "Alpha skill", triggers = listOf("a"), whenToUse = "Use alpha", instructions = body)).ok)

        val unknown = repo.toolCall("nope")
        assertFalse(unknown.ok)
        assertEquals("SKILL_NOT_FOUND", parseErrorCode(unknown.json))

        val ok = repo.toolCall("ALPHA")
        assertTrue(ok.ok)
        val obj = SkillJson.parse(ok.json) as Map<*, *>
        assertEquals(true, obj["ok"])
        assertEquals("alpha", obj["name"])
        assertEquals("1.0.0", obj["version"])
        assertEquals("Alpha skill", obj["description"])
        assertEquals("Use alpha", obj["when_to_use"])
        assertEquals(listOf("a"), obj["triggers"])
        assertEquals(body, obj["content"])
        assertEquals(false, obj["truncated"])
        assertEquals(emptyList<String>(), obj["files"])

        val clipped = repo.toolCall("alpha", maxChars = 10)
        val clippedObj = SkillJson.parse(clipped.json) as Map<*, *>
        assertEquals("A".repeat(10), clippedObj["content"])
        assertEquals(true, clippedObj["truncated"])

        val longBody = "x".repeat(30_000)
        assertTrue(repo.add(Skill(name = "huge", description = "Big body", instructions = longBody)).ok)
        val capped = repo.toolCall("huge", maxChars = 1_000_000)
        val cappedObj = SkillJson.parse(capped.json) as Map<*, *>
        assertEquals(SkillLimits.MAX_TOOL_CHARS, (cappedObj["content"] as String).length)
        assertEquals(true, cappedObj["truncated"])
        assertTrue(capped.json.length < SkillLimits.MAX_TOOL_CHARS + 2000)

        val notFoundHint = SkillJson.parse(unknown.json) as Map<*, *>
        val err = notFoundHint["error"] as Map<*, *>
        assertTrue((err["hint"] as String).contains("alpha"))
        assertEquals(false, err["retryable"])
    }

    @Test
    fun toolReadFileReadsTextAndRejectsUnsafeOrBinary() {
        val files = mapOf(
            "scripts/run.sh" to "echo hello".toByteArray(),
            "data.bin" to byteArrayOf(1, 2, 0, 3),
        )
        assertTrue(
            repo.add(
                Skill(
                    name = "alpha",
                    description = "d",
                    instructions = "body",
                    resources = listOf("scripts/run.sh", "data.bin"),
                ),
                files,
            ).ok,
        )

        val text = repo.toolReadFile("alpha", "scripts/run.sh")
        assertTrue(text.ok)
        val obj = SkillJson.parse(text.json) as Map<*, *>
        assertEquals("echo hello", obj["content"])
        assertEquals(false, obj["truncated"])
        assertEquals(10L, obj["bytes"])

        val clipped = SkillJson.parse(repo.toolReadFile("alpha", "scripts/run.sh", maxChars = 4).json) as Map<*, *>
        assertEquals("echo", clipped["content"])
        assertEquals(true, clipped["truncated"])

        assertEquals("UNSAFE_PATH", parseErrorCode(repo.toolReadFile("alpha", "../SKILL.md").json))
        assertEquals("FILE_NOT_FOUND", parseErrorCode(repo.toolReadFile("alpha", "nope.txt").json))
        assertEquals("UNSUPPORTED_FORMAT", parseErrorCode(repo.toolReadFile("alpha", "data.bin").json))
        assertEquals("INVALID_PARAMS", parseErrorCode(repo.toolReadFile("alpha", " ").json))
        assertEquals("SKILL_NOT_FOUND", parseErrorCode(repo.toolReadFile("missing", "a.txt").json))
    }

    // ---- UI models ----

    @Test
    fun uiStateListsRowsErrorsAndFilters() {
        File(root, "broken").mkdirs()
        File(root, "broken/skill.json").writeText("{}")
        File(root, "broken/SKILL.md").writeText("body")
        repo.add(
            Skill(
                name = "alpha",
                description = "Alpha skill",
                triggers = listOf("one"),
                instructions = "body",
            ),
            mapOf("a.txt" to "a".toByteArray()),
        )

        val state = repo.uiState()
        assertEquals(1, state.rows.size)
        assertEquals("alpha", state.rows[0].name)
        assertEquals(1, state.rows[0].fileCount)
        assertEquals(4, state.rows[0].bodyChars)
        assertEquals(1, state.errors.size)
        assertTrue(state.errors[0].startsWith("broken:"))
        assertTrue(state.index.contains("alpha"))

        val filtered = repo.uiState("zzz")
        assertTrue(filtered.rows.isEmpty())
        assertEquals("zzz", filtered.query)
    }

    // ---- helpers ----

    private fun assertCode(expected: String, result: SkillParseResult) {
        assertNotNull("expected error $expected", result.error)
        assertEquals(expected, result.error?.code)
    }

    private fun parseErrorCode(json: String): String {
        val obj = SkillJson.parse(json) as Map<*, *>
        assertEquals(false, obj["ok"])
        val error = obj["error"] as Map<*, *>
        assertTrue(error["reason"] is String)
        assertTrue(error["hint"] is String)
        assertTrue(error["retryable"] is Boolean)
        return error["code"] as String
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray =
        zipOfMap(linkedMapOf(*entries))

    private fun zipOfMap(entries: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
