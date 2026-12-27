// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.keepAside
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path

/** One change of what was learned about a car, with the reason. [from] is null for the first conclusion. */
@Serializable
data class LearnChange(val from: LearnedDelivery?, val to: LearnedDelivery, val because: LearnEvidence)

/**
 * What is remembered about one car's gear delivery: the person's setting, and what was learned from the car itself.
 *
 * @param learned the verdict, null while undetermined.
 * @param because the evidence the verdict rests on (for "learned: ... because ...").
 * @param contrary confirmations seen **against** the current verdict (the learned one, or the built-in table's) since
 *   the last supporting finding; the verdict changes only when this reaches [CONTRARY_NEEDED].
 * @param history the last [HISTORY_LIMIT] changes of the verdict, oldest first, each with its reason.
 */
@Serializable
data class CarGearRecord(
    val setting: GearDeliverySetting = GearDeliverySetting.AUTOMATIC,
    val learned: LearnedDelivery? = null,
    val because: LearnEvidence? = null,
    val contrary: Int = 0,
    val history: List<LearnChange> = emptyList(),
    /**
     * The person's limit for this car: a held Park needs a trusted speed or driving-status reading (or a new Park
     * report) received within this many milliseconds. Null: [GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS]. Set by
     * the person, never learned. Stored under the field name of the rule it replaces ("hold Park only while the car keeps
     * sending data", off by default), so older files load; their value is clamped into range, see
     * [effectiveMovementWithinMs].
     */
    @SerialName("carDataWithinMs")
    val movementWithinMs: Long? = null,
) {
    val isDefault: Boolean
        get() = setting == GearDeliverySetting.AUTOMATIC && learned == null && contrary == 0 && history.isEmpty() &&
                movementWithinMs == null

    /** The limit in force: [movementWithinMs] clamped to the allowed range, or the default. Never off, never unbounded. */
    val effectiveMovementWithinMs: Long
        get() = movementWithinMs?.coerceIn(
            GearDeliveryResolver.MIN_MOVEMENT_WITHIN_MS,
            GearDeliveryResolver.MAX_MOVEMENT_WITHIN_MS,
        ) ?: GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS

    /**
     * This record after [finding]. [prior] is what the built-in table says for the car, which counts as the current
     * verdict while nothing has been learned. **Pure.**
     *
     * - No current verdict: the finding sets it.
     * - The finding agrees with the current verdict: nothing changes except that contrary confirmations are cleared.
     * - It disagrees: it only counts. The verdict changes when [CONTRARY_NEEDED] confirmations have accumulated
     *   (a periodic finding of [Finding.weight] 2 is a long, regular run; an on-change finding is one more silent
     *   change), and the change is recorded in [history] with its reason.
     */
    fun withFinding(finding: Finding, prior: LearnedDelivery? = null): CarGearRecord {
        val current = learned ?: prior
        fun changed(): CarGearRecord = copy(
            learned = finding.delivery,
            because = finding.evidence,
            contrary = 0,
            history = (history + LearnChange(learned ?: prior, finding.delivery, finding.evidence)).takeLast(
                HISTORY_LIMIT
            ),
        )
        return when {
            current == null -> changed()
            current == finding.delivery -> if (contrary == 0) this else copy(contrary = 0)
            contrary + finding.weight >= CONTRARY_NEEDED -> changed()
            else -> copy(contrary = contrary + finding.weight)
        }
    }

    companion object {
        /** Confirmations against the current verdict needed to change it. */
        const val CONTRARY_NEEDED: Int = 2

        const val HISTORY_LIMIT: Int = 8
    }
}

/**
 * Where per-car gear delivery is remembered between sessions, keyed by a caller-supplied car key (see [CarKeys]).
 * Small on purpose; implementations: [InMemoryGearDeliveryStore] and [FileGearDeliveryStore].
 */
interface GearDeliveryStore {
    /** What is remembered for [carKey]; a default record when nothing is. Never throws. */
    fun read(carKey: String): CarGearRecord

    /** Remembers [record] for [carKey] (a default record forgets it). False when it could not be saved; nothing changed. */
    fun write(carKey: String, record: CarGearRecord): Boolean

    /** Every car key that has something remembered. */
    fun keys(): Set<String>
}

class InMemoryGearDeliveryStore : GearDeliveryStore {
    private val records = LinkedHashMap<String, CarGearRecord>()

    @Synchronized
    override fun read(carKey: String): CarGearRecord = records[carKey] ?: CarGearRecord()

    @Synchronized
    override fun write(carKey: String, record: CarGearRecord): Boolean {
        if (record.isDefault) records.remove(carKey) else records[carKey] = record
        return true
    }

    @Synchronized
    override fun keys(): Set<String> = records.keys.toSet()
}

/**
 * A [GearDeliveryStore] in one JSON file, `{"schema":1,"cars":{"<car key>":{"setting":"automatic","learned":"on_change"}}}`,
 * written whole through [StoreFiles.replace]: a temporary file forced to storage (fsync), then an atomic rename, so a
 * power cut leaves the old file or the new one. A file that cannot be read (damaged, or written by a newer schema) is
 * moved aside to `<name>.unreadable` (`-2`, `-3`, ... after that; never deleted or replaced), the store starts empty,
 * and [loadProblem] says so. If it cannot be moved aside, nothing is ever written over it: every write is refused.
 * A write that fails changes nothing in memory either.
 */
class FileGearDeliveryStore private constructor(
    private val path: Path,
    private val files: StoreFiles,
    private var records: Map<String, CarGearRecord>,
    val loadProblem: String?,
    private val writable: Boolean = true,
) : GearDeliveryStore {

    @Synchronized
    override fun read(carKey: String): CarGearRecord = records[carKey] ?: CarGearRecord()

    @Synchronized
    override fun keys(): Set<String> = records.keys.toSet()

    @Synchronized
    override fun write(carKey: String, record: CarGearRecord): Boolean {
        if (!writable) return false
        val next = if (record.isDefault) records - carKey else records + (carKey to record)
        return try {
            files.replace(path, encode(next))
            records = next
            true
        } catch (e: IOException) {
            false
        }
    }

    @Serializable
    private data class FileForm(val schema: Int, val cars: Map<String, CarGearRecord> = emptyMap())

    companion object {
        /** The file format this build writes; a newer one is not read. */
        const val SCHEMA: Int = 1

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** Opens [path] (it need not exist yet) through [files]. Never throws for bad content. */
        fun open(path: Path, files: StoreFiles = StoreFiles.SYSTEM): FileGearDeliveryStore {
            val problem: String
            try {
                if (!files.exists(path)) return FileGearDeliveryStore(path, files, emptyMap(), null)
                val form = json.decodeFromString(FileForm.serializer(), String(files.read(path), Charsets.UTF_8))
                if (form.schema in 1..SCHEMA) return FileGearDeliveryStore(path, files, form.cars, null)
                problem = "${path.fileName} has schema ${form.schema}; this build reads up to $SCHEMA"
            } catch (e: IllegalArgumentException) {
                return aside(path, files, "${path.fileName} is damaged (${e.message?.lineSequence()?.firstOrNull()})")
            } catch (e: IOException) {
                return aside(path, files, "${path.fileName} could not be read: ${e.message}")
            }
            return aside(path, files, problem)
        }

        private fun aside(path: Path, files: StoreFiles, problem: String): FileGearDeliveryStore = try {
            val kept = files.keepAside(path)
            FileGearDeliveryStore(path, files, emptyMap(), "$problem; started empty (kept as ${kept.fileName})")
        } catch (e: IOException) {
            // Nothing is written over a file that is still where it was: it may be the only copy.
            FileGearDeliveryStore(
                path, files, emptyMap(),
                "$problem; it could not be moved aside (${e.message}), so nothing is saved until it can be",
                writable = false,
            )
        }

        private fun encode(records: Map<String, CarGearRecord>): ByteArray =
            json.encodeToString(FileForm.serializer(), FileForm(SCHEMA, records)).toByteArray(Charsets.UTF_8)
    }
}

/**
 * Decides how one car delivers its gear, and remembers what a person said and what was learned about it.
 *
 * ### Resolution order ([resolve])
 *
 * 1. an explicit **per-car setting** that is not automatic ([setSetting]), or an explicit profile entry
 *    ([VehicleProfile]) when there is no per-car setting: source [DeliverySource.USER_SETTING];
 * 2. what was **learned** about the car (remembered per car key): source [DeliverySource.LEARNED]. A learned verdict
 *    changes only on strong contrary evidence ([CarGearRecord.withFinding]) and each change is kept with its reason;
 * 3. the car is in the **built-in table** ([BuiltInCars]): source [DeliverySource.BUILT_IN] (the table is the prior the
 *    learner must overcome, with the same strong contrary evidence);
 * 4. otherwise [DeliveryMode.UNDETERMINED] with source [DeliverySource.ASSUMED_UNDETERMINED]: treated like on-change
 *    until the car is seen repeating its gear.
 *
 * Settings and learned verdicts are kept per car key; a different key inherits nothing. A null key means "this car is not
 * identified": nothing is remembered; the monitor keeps what it learns for the session and files it under the key if
 * the car is identified later.
 */
class GearDeliveryResolver(
    private val store: GearDeliveryStore = InMemoryGearDeliveryStore(),
    val builtIn: BuiltInCars = BuiltInCars.STANDARD,
) {
    /** Everything remembered about [carKey] (a default record when nothing is). */
    fun record(carKey: String): CarGearRecord = store.read(carKey)

    fun setting(carKey: String?): GearDeliverySetting =
        carKey?.let { store.read(it).setting } ?: GearDeliverySetting.AUTOMATIC

    /** Sets (or, with [GearDeliverySetting.AUTOMATIC], clears) the person's choice for [carKey]. False when not saved. */
    fun setSetting(carKey: String, setting: GearDeliverySetting): Boolean =
        store.write(carKey, store.read(carKey).copy(setting = setting))

    /** What was learned about [carKey] and remembered, if anything. */
    fun learned(carKey: String?): LearnedDelivery? = carKey?.let { store.read(it).learned }

    /** The evidence the remembered verdict for [carKey] rests on, for "learned: ... because ...". */
    fun learnedBecause(carKey: String?): LearnEvidence? = carKey?.let { store.read(it).because }

    /** Every change of the verdict for [carKey] (up to [CarGearRecord.HISTORY_LIMIT]), oldest first, each with its reason. */
    fun history(carKey: String?): List<LearnChange> = carKey?.let { store.read(it).history }.orEmpty()

    /**
     * Folds a [Finding] about [carKey] into what is remembered ([CarGearRecord.withFinding], with the built-in table as
     * the prior): the first finding sets the verdict; a contrary one only changes it with enough confirmations. False when
     * it could not be saved (null key: nothing to save).
     */
    fun recordFinding(carKey: String?, finding: Finding): Boolean {
        if (carKey == null) return false
        val record = store.read(carKey)
        val next = record.withFinding(finding, builtIn.lookup(carKey)?.delivery)
        return next == record || store.write(carKey, next)
    }

    /**
     * Records a verdict as established fact (an import, a test, a person's confirmation): it counts for two
     * confirmations, so it replaces an earlier verdict at once.
     */
    fun recordLearned(carKey: String?, verdict: LearnedDelivery): Boolean =
        recordFinding(
            carKey,
            Finding(verdict, LearnEvidence(LearnReason.RECORDED), weight = CarGearRecord.CONTRARY_NEEDED)
        )

    /**
     * How long a held Park may go without a trusted speed or driving-status reading for [carKey], in milliseconds:
     * the person's limit, clamped to [MIN_MOVEMENT_WITHIN_MS]..[MAX_MOVEMENT_WITHIN_MS], else
     * [DEFAULT_MOVEMENT_WITHIN_MS] (also for a car that is not identified). Always in force.
     */
    fun movementRequirement(carKey: String?): Long =
        carKey?.let { store.read(it).effectiveMovementWithinMs } ?: DEFAULT_MOVEMENT_WITHIN_MS

    /** True when the person chose a limit for [carKey] (otherwise the default applies). */
    fun hasMovementRequirementSet(carKey: String?): Boolean = carKey?.let { store.read(it).movementWithinMs } != null

    /**
     * Sets the limit for [carKey] ([MIN_MOVEMENT_WITHIN_MS]..[MAX_MOVEMENT_WITHIN_MS]), or back to the default with
     * null. There is no "off". False when the value is out of range or it could not be saved; nothing changes then.
     */
    fun setMovementRequirement(carKey: String, withinMs: Long?): Boolean {
        if (withinMs != null && withinMs !in MIN_MOVEMENT_WITHIN_MS..MAX_MOVEMENT_WITHIN_MS) return false
        return store.write(carKey, store.read(carKey).copy(movementWithinMs = withinMs))
    }

    /** Forgets what was learned about [carKey], with its history (the person's setting stays). */
    fun forgetLearned(carKey: String): Boolean =
        store.write(
            carKey,
            store.read(carKey).copy(learned = null, because = null, contrary = 0, history = emptyList())
        )

    /**
     * How [carKey] is treated now. [observed] is what the live gear stream has shown this session ([GearLearner]);
     * [explicit] is a setting from a profile (used when there is no per-car setting).
     */
    fun resolve(
        carKey: String?,
        observed: LearnedDelivery? = null,
        explicit: GearDeliverySetting? = null,
    ): GearDeliveryResolution =
        resolve(carKey?.let { store.read(it) } ?: CarGearRecord(), carKey, observed, explicit)

    /**
     * [resolve] for a record the caller holds (a car that is not identified keeps what it learned in memory, for the
     * session). [observed] is a verdict from outside any record, used only when the record and the table have none.
     */
    fun resolve(
        record: CarGearRecord,
        carKey: String?,
        observed: LearnedDelivery? = null,
        explicit: GearDeliverySetting? = null,
    ): GearDeliveryResolution {
        val chosen = record.setting.takeIf { it != GearDeliverySetting.AUTOMATIC }
            ?: explicit?.takeIf { it != GearDeliverySetting.AUTOMATIC }
        if (chosen != null) {
            val mode = if (chosen == GearDeliverySetting.PERIODIC) DeliveryMode.PERIODIC else DeliveryMode.ON_CHANGE
            return GearDeliveryResolution(mode, DeliverySource.USER_SETTING)
        }
        // What was learned (which only changed on strong contrary evidence) beats the table, which beats nothing.
        fun of(d: LearnedDelivery) =
            if (d == LearnedDelivery.PERIODIC) DeliveryMode.PERIODIC else DeliveryMode.ON_CHANGE
        record.learned?.let { return GearDeliveryResolution(of(it), DeliverySource.LEARNED) }
        builtIn.lookup(carKey)?.let { return GearDeliveryResolution(of(it.delivery), DeliverySource.BUILT_IN) }
        observed?.let { return GearDeliveryResolution(of(it), DeliverySource.LEARNED) }
        return GearDeliveryResolution(DeliveryMode.UNDETERMINED, DeliverySource.ASSUMED_UNDETERMINED)
    }

    companion object {
        /**
         * The default limit: a 1 Hz speed with several readings lost in a row still keeps a hold, while a channel
         * that stalls is noticed within 10 s. A strict 2 s window would end the hold of a car with a slow cadence.
         */
        const val DEFAULT_MOVEMENT_WITHIN_MS: Long = 10_000
        const val MIN_MOVEMENT_WITHIN_MS: Long = 3_000
        const val MAX_MOVEMENT_WITHIN_MS: Long = 600_000

        /** A resolver that remembers nothing between runs, with the standard built-in table. */
        fun inMemory(): GearDeliveryResolver = GearDeliveryResolver()
    }
}
