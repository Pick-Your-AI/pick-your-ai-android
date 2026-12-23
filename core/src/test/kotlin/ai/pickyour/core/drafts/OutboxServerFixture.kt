package ai.pickyour.core.drafts

import ai.pickyour.core.importing.BoundedJsonReader
import ai.pickyour.core.importing.JsonInputResult

/** Frozen build bytes for requests: the example build with its identity and revision replaced. */
internal object OutboxBuilds {
    private fun sample() = requireNotNull(OutboxBuilds::class.java.getResourceAsStream("/contracts/v1/examples/build.json")).use {
        (BoundedJsonReader().read(it) as JsonInputResult.Parsed).value
    }

    fun candidate(id: String, revision: Long, name: String? = null): ByteArray {
        val node = sample()
        node.put("id", id).put("revision", revision)
        if (name != null) node.put("name", name)
        return node.toString().toByteArray(Charsets.UTF_8)
    }
}

/** A write request whose candidate carries revision expected + 1 unless told otherwise. */
internal fun req(
    build: String = "build.a1",
    kind: OutboxOperationKind = OutboxOperationKind.REPLACE,
    local: Long = 1L,
    expected: Long = 1L,
    revision: Long = expected + 1,
    name: String? = null,
) = EnqueueRequest(build, kind, local, expected, OutboxBuilds.candidate(build, revision, name))

/** Deterministic keys; [count] is how many were drawn. */
internal class Keys {
    var count = 0
    val supplier: () -> String = { "key-${++count}" }
}

internal fun enabled(store: OutboxStore, keys: Keys = Keys()) = DurableOutbox(store, RemoteWrites.ENABLED, keys.supplier)
internal fun snapshotOf(store: OutboxStore) = (store.read() as OutboxRead.Loaded).snapshot
internal fun bytesOf(store: OutboxStore) = OutboxEnvelope.encode(snapshotOf(store))
internal fun queued(result: Enqueue) = (result as Enqueue.Queued).record
internal fun recordOf(store: OutboxStore, id: String) = snapshotOf(store).records.single { it.operationId == id }

/** A store that counts calls and can refuse or doubt writes. Nothing here is a real failure of the inner store. */
internal class FaultyStore(val inner: OutboxStore) : OutboxStore {
    var reads = 0
    var writes = 0
    var failWrites: OutboxStorageFailure? = null
    /** Writes for real, then reports that the write may or may not have happened. */
    var uncertainWrites = false
    /** Reports that the write may have happened and does NOT write: the install really failed. */
    var uncertainWithoutWriting = false
    /** After an uncertain answer, the next read fails once. */
    var failReadAfterUncertain = false
    private var failNextRead = false

    override fun read(): OutboxRead {
        reads++
        if (failNextRead) { failNextRead = false; return OutboxRead.Failed(OutboxStorageFailure.IO_FAILURE) }
        return inner.read()
    }

    /** When set, the room report fails with this reason. */
    var capacityFailure: OutboxStorageFailure? = null

    override fun capacity(): OutboxCapacity = capacityFailure?.let { OutboxCapacity.Failed(it) } ?: inner.capacity()

    override fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite {
        writes++
        failWrites?.let { return OutboxWrite.Failed(it) }
        if (uncertainWithoutWriting) {
            failNextRead = failReadAfterUncertain
            return OutboxWrite.Uncertain(OutboxVersion(this, "not-stored"))
        }
        val result = inner.write(expected, next)
        if (uncertainWrites && result is OutboxWrite.Written) {
            failNextRead = failReadAfterUncertain
            return OutboxWrite.Uncertain(result.version)
        }
        return result
    }
}

/**
 * A fixture service: commits revisions by compare-and-swap on the build head and replays the original
 * answer when it sees a key again. Only tests have it; the code under test never reaches a server.
 */
internal class FixtureServer {
    private val heads = HashMap<String, Long>()
    private val replies = HashMap<String, ResponseOutcome>()
    val committed = ArrayList<Triple<String, String, Long>>()
    var requests = 0

    fun seed(build: String, head: Long) { heads[build] = head }
    fun head(build: String) = heads[build] ?: 0L

    fun deliver(delivery: Delivery): ResponseOutcome {
        requests++
        replies[delivery.operationId]?.let { return it }
        val head = head(delivery.buildId)
        val outcome = if (delivery.expectedServerRevision != head) ResponseOutcome.Conflict(head) else {
            heads[delivery.buildId] = head + 1
            committed += Triple(delivery.buildId, delivery.operationId, head + 1)
            ResponseOutcome.Acknowledged(head + 1)
        }
        replies[delivery.operationId] = outcome
        return outcome
    }
}
