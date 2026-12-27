// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/** `:core`'s file store under a private directory, as the app opens it: restore after process death, and recovery. */
class PersistenceTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val clock = Clock { 5_000L }

    private fun open(dir: Path): () -> OpenedStore = { Storage.open(dir, clock, { DefaultScreens.builtIn() }) }

    @Test
    fun aSavedChangeIsRestoredByANewProcess() = runTest {
        val dir = temp.root.toPath().resolve("screens")
        val first = HomeFixture(this, openStore = open(dir))
        first.controller.start()
        runCurrent()
        assertNull(first.state.storeNotice)
        first.send(EditIntent.ChooseContent(PaneId("p3"), PaneContent.Empty), EditIntent.SaveAs("Weekend"))
        runCurrent()
        val saved = first.state.document!!

        // A new controller over the same directory is what the app sees after process death or a reboot.
        val second = HomeFixture(this, openStore = open(dir))
        second.controller.start()
        runCurrent()
        assertEquals(saved, second.state.document)
        assertEquals(listOf("Weekend"), second.state.namedScreens)
        assertNull(second.state.storeNotice)
    }

    @Test
    fun aCorruptFileStillOpensHomeWithTheLastGoodLayoutAndANotice() = runTest {
        val dir = temp.root.toPath().resolve("screens")
        val first = HomeFixture(this, openStore = open(dir))
        first.controller.start()
        runCurrent()
        val lastGood = first.state.document!!
        first.send(EditIntent.ChooseContent(PaneId("p3"), PaneContent.Empty))
        runCurrent()

        Files.write(dir.resolve(FileScreenStore.MAIN), "{ not json".toByteArray())

        val second = HomeFixture(this, openStore = open(dir))
        second.controller.start()
        runCurrent()
        assertTrue(second.state.ready)
        assertEquals(lastGood, second.state.document)
        val notice = second.state.storeNotice!!
        assertEquals(NoticeKind.STORE_RECOVERED, notice.kind)
        val detail = notice.detail!!
        assertTrue(detail, detail.contains("backup"))
        assertTrue(
            Files.list(dir)
                .use { s -> s.anyMatch { it.fileName.toString().startsWith(FileScreenStore.CORRUPT_PREFIX) } })
    }

    @Test
    fun anUnusableDirectoryFallsBackToMemoryAndSaysSo() = runTest {
        val blocker = temp.newFile("not-a-directory").toPath()
        val f = HomeFixture(this, openStore = open(blocker.resolve("screens")))
        f.controller.start()
        runCurrent()
        assertTrue(f.state.ready)
        assertEquals(DefaultScreens.builtIn().layout, f.state.document!!.layout)
        assertEquals(NoticeKind.STORE_UNAVAILABLE, f.state.storeNotice!!.kind)
    }
}
