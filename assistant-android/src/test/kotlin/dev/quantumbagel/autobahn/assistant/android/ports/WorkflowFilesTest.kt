// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Path

class WorkflowFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, "assistant/workflows.json")
    private val desk = Workflow("Desk", listOf(WorkflowStep(WorkflowOp.CLOSE, "app:com.example.abacus")))
    private val drive = Workflow(
        "Morning drive",
        listOf(
            WorkflowStep(WorkflowOp.PLACE, "app:com.example.abacus", "tile:clock", "end"),
            WorkflowStep(WorkflowOp.SCREEN, "Café \"1\""),
            WorkflowStep(WorkflowOp.TYPE, "app:com.example.notes"),
        ),
    )

    private class Files(var failing: String? = null) : StoreFiles by StoreFiles.SYSTEM {
        val log = ArrayList<String>()

        private fun step(name: String, path: Path) {
            log += "$name ${path.fileName}"
            if (failing == name) throw IOException("injected $name failure")
        }

        override fun read(path: Path): ByteArray {
            step("read", path)
            return StoreFiles.SYSTEM.read(path)
        }

        override fun writeSynced(path: Path, bytes: ByteArray) {
            step("write+fsync", path)
            StoreFiles.SYSTEM.writeSynced(path, bytes)
        }

        override fun rename(from: Path, to: Path) {
            step("rename", from)
            StoreFiles.SYSTEM.rename(from, to)
        }
    }

    private fun write(bytes: ByteArray) {
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
    }

    @Test
    fun nothingSavedIsEmptyAndReadingWritesNothing() {
        assertEquals(emptyList<Workflow>(), WorkflowFiles.store(folder.root).load())
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun whatIsSavedIsThereForTheNextStore() {
        WorkflowFiles.store(folder.root).save(listOf(desk, drive))
        assertEquals(listOf(desk, drive), WorkflowFiles.store(folder.root).load())
        assertTrue(file.readText().startsWith("{\"format\":1,\"workflows\":["))
        assertEquals("no temporary file is left", listOf("workflows.json"), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun anythingUnknownOrDamagedIsRefusedWholeAndNeverWrittenOver() {
        val step = """{"op":"CLOSE","target":"app:com.example.abacus"}"""
        val good = """{"format":1,"workflows":[{"name":"Desk","steps":[$step]}]}"""
        write(good.encodeToByteArray())
        assertEquals(listOf(desk), WorkflowFiles.store(folder.root).load())

        val damaged = listOf(
            "",
            "[]",
            good.dropLast(1),
            "$good x",
            good.replace("\"format\":1,", ""),
            good.replace("\"format\":1", "\"format\":2"),
            good.replace("\"format\":1", "\"format\":\"1\""),
            good.replace("\"format\":1", "\"format\":1,\"secret\":true"),
            good.replace("\"name\"", "\"secret\":\"x\",\"name\""),
            good.replace("\"op\"", "\"secret\":\"x\",\"op\""),
            good.replace("CLOSE", "SECRET"),
            good.replace("\"name\":\"Desk\",", ""),
            good.replace("\"format\":1", "\"format\":1,\"format\":1"),
            good.replace("\"workflows\"", "\"workflows\":[],\"workflows\""),
            good.replace("\"name\"", "\"name\":\"secret\",\"name\""),
            good.replace("\"name\"", "\"\\u006eame\":\"secret\",\"name\""),
            good.replace("\"op\"", "\"op\":\"FULLSCREEN\",\"op\""),
            good.replace("\"target\"", "\"target\":\"app:com.example.secret\",\"target\""),
            """{"format":1}""",
            """{"format":1,"workflows":{}}""",
        ).map { it.encodeToByteArray() } + byteArrayOf(0xC3.toByte(), 0x28) + ByteArray(WorkflowFiles.MAX_BYTES + 1) { ' '.code.toByte() }
        for (bytes in damaged) {
            val label = bytes.decodeToString().take(120)
            write(bytes)
            val store = WorkflowFiles.store(folder.root)
            val problem = assertThrows(label, IOException::class.java) { store.load() }
            assertFalse(label, problem.message.orEmpty().contains("secret", ignoreCase = true))
            assertNull(label, problem.cause)
            assertThrows(label, IOException::class.java) { store.save(listOf(drive)) }
            val book = WorkflowBook(store)
            assertThrows(label, IllegalStateException::class.java) { book.add(drive) }
            assertArrayEquals(label, bytes, file.readBytes())
            assertEquals(label, listOf("workflows.json"), file.parentFile!!.list()!!.toList())

            book.forgetAll()
            assertEquals(label, emptyList<Workflow>(), WorkflowFiles.store(folder.root).load())
        }
    }

    @Test
    fun whatLooksLikeAFieldInsideAValueIsNotOne() {
        val odd = Workflow("Desk", listOf(WorkflowStep(WorkflowOp.SCREEN, "\"name\": \\\"a\\"), WorkflowStep(WorkflowOp.SCREEN, "b: {c}")))
        WorkflowFiles.store(folder.root).save(listOf(odd, drive))
        assertEquals(listOf(odd, drive), WorkflowFiles.store(folder.root).load())
    }

    @Test
    fun aFileThatIsThereButCannotBeReadIsNotAnEmptyStore() {
        WorkflowFiles.store(folder.root).save(listOf(desk))
        val before = file.readBytes()
        val files = Files(failing = "read")
        val store = WorkflowFiles.store(folder.root, files)
        assertThrows(IOException::class.java) { store.load() }
        assertThrows(IOException::class.java) { store.save(listOf(drive)) }
        assertArrayEquals(before, file.readBytes())
        files.failing = null
        assertEquals(listOf(desk), store.load())
    }

    @Test
    fun aSaveIsForcedToStorageBeforeItReplacesTheFileAndAFailedOneChangesNothing() {
        val files = Files()
        val store = WorkflowFiles.store(folder.root, files)
        store.save(listOf(desk))
        assertEquals(
            listOf("read workflows.json", "write+fsync workflows.json.tmp", "rename workflows.json.tmp"), files.log,
        )
        val before = file.readBytes()
        for (step in listOf("write+fsync", "rename")) {
            files.failing = step
            assertThrows(step, IOException::class.java) { store.save(listOf(desk, drive)) }
            assertThrows(step, IOException::class.java) { store.save(emptyList()) }
            assertArrayEquals(step, before, file.readBytes())
        }
    }

    @Test
    fun theLargestBookFitsAndMoreIsRefused() {
        val longest = "app:com." + "x".repeat(246)
        val steps = List(WorkflowBook.MAX_STEPS) { WorkflowStep(WorkflowOp.REPLACE, longest + "a", longest + "b") }
        val all = List(WorkflowBook.MAX_WORKFLOWS) { i ->
            Workflow("朝".repeat(WorkflowBook.MAX_NAME - 2) + (10 + i), steps).also { WorkflowBook.validate(it) }
        }
        val store = WorkflowFiles.store(folder.root)
        store.save(all)
        assertEquals(all, WorkflowBook(WorkflowFiles.store(folder.root)).view())

        assertThrows(IOException::class.java) { store.save(all + all) }
        assertEquals(all, store.load())
    }
}
