// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class GearDeliveryResolverTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val accord = requireNotNull(CarKeys.of("Honda", "Accord", "2023"))

    private fun resolver() = GearDeliveryResolver(InMemoryGearDeliveryStore())

    // ------------------------------------------------------------------ resolution order

    @Test
    fun anUnknownCarIsUndeterminedAndAssumedOnChange() {
        val r = resolver().resolve("some/car/2020")
        assertEquals(GearDeliveryResolution(DeliveryMode.UNDETERMINED, DeliverySource.ASSUMED_UNDETERMINED), r)
        assertTrue("undetermined holds until the car is seen repeating its gear", r.holdsPark)
        assertEquals(
            GearDeliveryResolution(DeliveryMode.UNDETERMINED, DeliverySource.ASSUMED_UNDETERMINED),
            resolver().resolve(null)
        )
    }

    @Test
    fun aPerCarSettingWinsOverEverythingElse() {
        val r = resolver()
        r.recordLearned(accord, LearnedDelivery.PERIODIC)
        assertTrue(r.setSetting(accord, GearDeliverySetting.ON_CHANGE))
        assertEquals(
            GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.USER_SETTING),
            r.resolve(accord, observed = LearnedDelivery.PERIODIC)
        )
        r.setSetting(accord, GearDeliverySetting.PERIODIC)
        val strict = r.resolve(accord)
        assertEquals(GearDeliveryResolution(DeliveryMode.PERIODIC, DeliverySource.USER_SETTING), strict)
        assertFalse(strict.holdsPark)
        r.setSetting(accord, GearDeliverySetting.AUTOMATIC)
        assertEquals(DeliverySource.LEARNED, r.resolve(accord).source)
    }

    @Test
    fun aProfileEntryIsUsedWhenThereIsNoPerCarSetting() {
        val r = resolver()
        assertEquals(DeliverySource.USER_SETTING, r.resolve("x/y/1", explicit = GearDeliverySetting.ON_CHANGE).source)
        assertEquals(DeliveryMode.PERIODIC, r.resolve("x/y/1", explicit = GearDeliverySetting.PERIODIC).mode)
        r.setSetting("x/y/1", GearDeliverySetting.PERIODIC)
        assertEquals(
            "the person's per-car setting beats the profile",
            DeliveryMode.PERIODIC,
            r.resolve("x/y/1", explicit = GearDeliverySetting.ON_CHANGE).mode
        )
        assertEquals(DeliveryMode.UNDETERMINED, r.resolve("z/z/1", explicit = GearDeliverySetting.AUTOMATIC).mode)
    }

    @Test
    fun theBuiltInTableHoldsOnlyCarsTheNotesEstablish() {
        val cars = BuiltInCars.STANDARD.all
        assertEquals(listOf("honda/accord/2023"), cars.map { it.key })
        assertEquals(LearnedDelivery.ON_CHANGE, cars.single().delivery)
        assertTrue(cars.single().evidence, "first drive 2026-12-05" in cars.single().evidence)
        assertNull(
            "the Expedition has no recorded gear behaviour",
            BuiltInCars.STANDARD.lookup(CarKeys.of("Ford", "Expedition", "2016"))
        )
        assertEquals(
            GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.BUILT_IN),
            resolver().resolve(accord)
        )
        assertEquals(
            "a different year of the same model is not the listed car",
            DeliveryMode.UNDETERMINED,
            resolver().resolve(CarKeys.of("Honda", "Accord", "2019")).mode,
        )
    }

    @Test
    fun aLearnedVerdictBeatsTheTableOnlyAfterStrongContraryEvidence() {
        val r = resolver()
        val periodic = Finding(LearnedDelivery.PERIODIC, LearnEvidence(LearnReason.PERIODIC_REPEATS, 4, 1_000))
        r.recordFinding(accord, periodic)
        assertEquals(
            "one confirmation: the table still decides",
            GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.BUILT_IN),
            r.resolve(accord)
        )
        r.recordFinding(accord, periodic)
        assertEquals(GearDeliveryResolution(DeliveryMode.PERIODIC, DeliverySource.LEARNED), r.resolve(accord))
        assertEquals(LearnedDelivery.ON_CHANGE, r.history(accord).single().from)
        assertEquals(LearnReason.PERIODIC_REPEATS, r.learnedBecause(accord)?.reason)
    }

    @Test
    fun learnedOnChangeIsRememberedPerCarAndNeverInheritedByAnother() {
        val r = resolver()
        assertTrue(r.recordLearned("a/b/1", LearnedDelivery.ON_CHANGE))
        assertEquals(GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.LEARNED), r.resolve("a/b/1"))
        assertEquals(DeliveryMode.UNDETERMINED, r.resolve("a/b/2").mode)
        assertEquals(DeliveryMode.UNDETERMINED, r.resolve(null).mode)
        assertFalse("nothing is remembered for an unidentified car", r.recordLearned(null, LearnedDelivery.ON_CHANGE))
    }

    @Test
    fun aVerdictChangesBothWaysOnlyOnStrongEvidenceAndForgettingStartsOver() {
        val r = resolver()
        val onChange =
            Finding(LearnedDelivery.ON_CHANGE, LearnEvidence(LearnReason.ON_CHANGE_SILENCE, silenceMs = 40_000))
        val periodic = Finding(LearnedDelivery.PERIODIC, LearnEvidence(LearnReason.PERIODIC_REPEATS, 4, 1_000))
        r.recordFinding("a/b/1", onChange)
        r.recordFinding("a/b/1", periodic)
        assertEquals(LearnedDelivery.ON_CHANGE, r.learned("a/b/1"))
        r.recordFinding("a/b/1", periodic)
        assertEquals(LearnedDelivery.PERIODIC, r.learned("a/b/1"))
        r.recordFinding("a/b/1", onChange)
        assertEquals(LearnedDelivery.PERIODIC, r.learned("a/b/1"))
        r.recordFinding("a/b/1", onChange)
        assertEquals(LearnedDelivery.ON_CHANGE, r.learned("a/b/1"))
        assertEquals(3, r.history("a/b/1").size)
        // a fact recorded from outside replaces at once
        r.recordLearned("a/b/1", LearnedDelivery.PERIODIC)
        assertEquals(LearnedDelivery.PERIODIC, r.learned("a/b/1"))
        r.forgetLearned("a/b/1")
        assertNull(r.learned("a/b/1"))
        assertEquals(emptyList<LearnChange>(), r.history("a/b/1"))
    }

    @Test
    fun carKeysAreNormalisedAndNeedAMakeAndAModel() {
        assertEquals("honda/accord/2023", CarKeys.of("  Honda ", "ACCORD", "2023"))
        assertEquals("ford/f 150/unknown", CarKeys.of("Ford", "F  150", null))
        assertEquals("partial:model=accord;year=2023", CarKeys.of(null, "Accord", "2023"))
        assertEquals("partial:make=honda;year=2023", CarKeys.of("Honda", " ", "2023"))
        assertNull(CarKeys.of(null, " ", null))
    }

    // ------------------------------------------------------------------ persistence

    @Test
    fun theFileStoreRestoresSettingsAndWhatWasLearnedInALaterRun() {
        val path = folder.root.toPath().resolve("gear-delivery.json")
        val first = GearDeliveryResolver(FileGearDeliveryStore.open(path))
        first.recordLearned("a/b/1", LearnedDelivery.ON_CHANGE)
        first.setSetting("c/d/2", GearDeliverySetting.PERIODIC)

        val text = String(Files.readAllBytes(path))
        assertTrue(text, "\"schema\":1" in text)
        assertTrue(text, "\"on_change\"" in text && "\"periodic\"" in text)

        val second = GearDeliveryResolver(FileGearDeliveryStore.open(path))
        assertEquals(DeliverySource.LEARNED, second.resolve("a/b/1").source)
        assertEquals(DeliveryMode.ON_CHANGE, second.resolve("a/b/1").mode)
        assertEquals(GearDeliverySetting.PERIODIC, second.setting("c/d/2"))
        assertEquals(DeliveryMode.UNDETERMINED, second.resolve("e/f/3").mode)
    }

    @Test
    fun aDefaultRecordIsNotStoredAndForgettingCleansTheFile() {
        val path = folder.root.toPath().resolve("g.json")
        val store = FileGearDeliveryStore.open(path)
        val r = GearDeliveryResolver(store)
        r.setSetting("a/b/1", GearDeliverySetting.ON_CHANGE)
        assertEquals(setOf("a/b/1"), store.keys())
        r.setSetting("a/b/1", GearDeliverySetting.AUTOMATIC)
        assertEquals(emptySet<String>(), store.keys())
        assertEquals(emptySet<String>(), FileGearDeliveryStore.open(path).keys())
    }

    @Test
    fun aDamagedOrNewerFileIsKeptAsideAndTheStoreStartsEmpty() {
        val dir = folder.root.toPath()
        val damaged = dir.resolve("damaged.json")
        Files.write(damaged, "{ not json".toByteArray())
        val a = FileGearDeliveryStore.open(damaged)
        assertNotNull(a.loadProblem)
        assertEquals(emptySet<String>(), a.keys())
        assertTrue(Files.exists(dir.resolve("damaged.json.unreadable")))

        val newer = dir.resolve("newer.json")
        Files.write(newer, "{\"schema\":2,\"cars\":{\"a/b/1\":{\"setting\":\"periodic\"}}}".toByteArray())
        val b = FileGearDeliveryStore.open(newer)
        assertTrue(b.loadProblem!!, "schema 2" in b.loadProblem!!)
        assertTrue(Files.exists(dir.resolve("newer.json.unreadable")))
        assertTrue(GearDeliveryResolver(b).setSetting("a/b/1", GearDeliverySetting.ON_CHANGE))
    }

    @Test
    fun aFailedWriteChangesNothing() {
        val blocker = folder.newFile("blocker")
        val store = FileGearDeliveryStore.open(blocker.toPath().resolve("inside").resolve("g.json"))
        val r = GearDeliveryResolver(store)
        assertFalse(r.setSetting("a/b/1", GearDeliverySetting.PERIODIC))
        assertEquals(GearDeliverySetting.AUTOMATIC, r.setting("a/b/1"))
        assertEquals(emptySet<String>(), store.keys())
    }

    @Test
    fun theWireNamesAreStable() {
        assertEquals(listOf("automatic", "periodic", "on_change"), GearDeliverySetting.entries.map { it.wire })
        assertEquals(listOf("periodic", "on_change", "undetermined"), DeliveryMode.entries.map { it.wire })
        assertEquals(
            listOf("user_setting", "built_in", "learned", "assumed_undetermined"),
            DeliverySource.entries.map { it.wire })
        assertEquals(
            listOf(
                "fresh",
                "held",
                "no_park_report",
                "not_held_periodic",
                "not_held_link_interrupted",
                "not_held_link_silent",
                "not_held_no_liveness_reports",
                "not_held_contrary_evidence",
                "not_held_sensors_lost",
                "not_held_no_movement_signal",
                "not_held_car_data_quiet",
                "not_held_movement_lost",
                "not_held_gear_not_reestablished",
                "not_held_moved_since_park",
                "not_held_movement_data_stale",
            ),
            GearHoldCode.entries.map { it.wire },
        )
    }
}
