package ai.pickyour.core.drafts

import ai.pickyour.core.cache.*
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.DirectoryIteratorException
import java.nio.file.attribute.BasicFileAttributes

/**
 * JVM file-backed outbox, written the way the draft store writes: every snapshot is an immutable
 * content-addressed artifact installed through [VerifiedArtifactCache] (staged file synced, atomic rename,
 * pointer swap, directory sync), one transaction lock, compare-and-swap on the active hash.
 *
 * Nothing is created until the first write, so a disabled outbox leaves the directory untouched. The caller
 * provides an existing, durably provisioned app-private directory. This is a JVM adapter: Android filesystem
 * and power-loss behavior are unverified, and "process death" in tests is simulated by reopening a new instance.
 * The cache never evicts, so retained history is bounded only by [RETENTION], which is a lifetime ceiling on
 * the number of writes; a full store reports LIMIT_EXCEEDED and does not discard anything (open owner decision,
 * see docs/OUTBOX.md). [capacity] reports what is left so the facade can stop taking new work while records it
 * already holds can still be marked and resolved. That report is advisory: it is read outside the cache's own
 * install lock, so another writer may use the room first, and the cache's refusal stays the hard stop.
 */
class FileOutboxStore internal constructor(
    directory: Path,
    private val cacheFactory: (Path) -> VerifiedArtifactCache,
    private val syncDirectory: (Path) -> Unit,
    private val retention: CacheRetentionLimits,
) : OutboxStore {
    constructor(directory: Path) : this(directory, RETENTION)
    /** Smaller or larger retention for tests; [capacity] and the cache it builds use the same limits. */
    internal constructor(directory: Path, retention: CacheRetentionLimits) :
        this(directory, { VerifiedArtifactCache(it, OutboxLimits.MAX_SNAPSHOT_BYTES, retention) },
            { path -> FileChannel.open(path, READ).use { it.force(true) } }, retention)
    /** The factory is handed the same limits [capacity] counts with, so the two cannot disagree. */
    internal constructor(directory: Path, retention: CacheRetentionLimits, cacheFactory: (Path, CacheRetentionLimits) -> VerifiedArtifactCache) :
        this(directory, { cacheFactory(it, retention) }, { path -> FileChannel.open(path, READ).use { it.force(true) } }, retention)

    private val root: Path
    private val store: Path
    init {
        require(Files.isDirectory(directory, NOFOLLOW_LINKS)) { "An existing durable store directory is required" }
        root = directory.toRealPath()
        store = root.resolve("outbox")
    }

    override fun read(): OutboxRead {
        if (!Files.exists(store, NOFOLLOW_LINKS)) return OutboxRead.Loaded(OutboxSnapshot.EMPTY, null)
        return guarded({ OutboxRead.Failed(it) }) {
            when (val current = load()) {
                is Current.Failed -> OutboxRead.Failed(current.reason)
                is Current.Loaded -> {
                    // An uncertain install may have renamed the pointer before syncing its directory.
                    // Confirm it under the transaction lock before exposing the snapshot.
                    if (current.version != null) syncDirectory(store)
                    OutboxRead.Loaded(current.snapshot, current.version)
                }
            }
        }
    }

    override fun write(expected: OutboxVersion?, next: OutboxSnapshot): OutboxWrite {
        var attemptedHash: ArtifactHash? = null
        return guarded({ reason -> attemptedHash?.let { OutboxWrite.Uncertain(version(it)) } ?: OutboxWrite.Failed(reason) }) {
            // Every acknowledged write must be reopenable under the same strict decode.
            val bytes = try { OutboxEnvelope.encodeVerified(next) } catch (failure: OutboxEnvelopeFailure) {
                return@guarded OutboxWrite.Failed(failure.reason)
            }
            if (Files.exists(store, NOFOLLOW_LINKS) && !Files.isDirectory(store, NOFOLLOW_LINKS)) {
                return@guarded OutboxWrite.Failed(OutboxStorageFailure.CORRUPT)
            }
            Files.createDirectories(store)
            // Sync the parent even when the child already exists: an earlier creation may have failed
            // between mkdir and the parent entry becoming durable.
            syncDirectory(root)
            val current = load()
            if (current is Current.Failed) return@guarded OutboxWrite.Failed(current.reason)
            val have = (current as Current.Loaded).version
            if (expected != have) return@guarded OutboxWrite.Conflict
            val hash = ArtifactHash(sha256Hex(bytes))
            attemptedHash = hash
            when (val result = cacheFactory(store).install(hash, bytes.inputStream())) {
                is CacheInstall.Activated -> OutboxWrite.Written(version(hash))
                is CacheInstall.ActivationUncertain -> OutboxWrite.Uncertain(version(hash))
                is CacheInstall.Failed -> { attemptedHash = null; OutboxWrite.Failed(map(result.reason)) }
            }
        }
    }

    /**
     * Room left under [retention], counted the way the cache counts it (VerifiedArtifactCache.enforceRetention):
     * only regular `<64 hex>.bin` files, a non-regular one is corrupt, and a new snapshot is accepted while the
     * files already kept are fewer than the file limit and the new bytes fit in what is left of the byte limit.
     */
    override fun capacity(): OutboxCapacity {
        if (!Files.exists(store, NOFOLLOW_LINKS)) return OutboxCapacity.Free(retention.maxArtifacts.toLong(), retention.maxRetainedBytes)
        return guarded({ OutboxCapacity.Failed(it) }) { measure() }
    }

    private fun measure(): OutboxCapacity {
        if (!Files.isDirectory(store, NOFOLLOW_LINKS)) return OutboxCapacity.Failed(OutboxStorageFailure.CORRUPT)
        var files = 0L
        var bytes = 0L
        try {
            Files.newDirectoryStream(store).use { entries ->
                for (entry in entries) {
                    if (!ARTIFACT_NAME.matches(entry.fileName.toString())) continue
                    val attributes = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    if (!attributes.isRegularFile) return OutboxCapacity.Failed(OutboxStorageFailure.CORRUPT)
                    files++
                    bytes += attributes.size()
                }
            }
        } catch (_: DirectoryIteratorException) { return OutboxCapacity.Failed(OutboxStorageFailure.IO_FAILURE) }
        return OutboxCapacity.Free(maxOf(0L, retention.maxArtifacts - files), maxOf(0L, retention.maxRetainedBytes - bytes))
    }

    private sealed interface Current {
        class Loaded(val snapshot: OutboxSnapshot, val version: OutboxVersion?) : Current
        class Failed(val reason: OutboxStorageFailure) : Current
    }

    private fun load(): Current {
        if (!Files.exists(store, NOFOLLOW_LINKS)) return Current.Loaded(OutboxSnapshot.EMPTY, null)
        if (!Files.isDirectory(store, NOFOLLOW_LINKS)) return Current.Failed(OutboxStorageFailure.CORRUPT)
        return when (val read = cacheFactory(store).active()) {
            CacheRead.Missing -> Current.Loaded(OutboxSnapshot.EMPTY, null)
            is CacheRead.Failed -> Current.Failed(map(read.reason))
            is CacheRead.Available -> try {
                Current.Loaded(OutboxEnvelope.decode(read.bytes), version(read.hash))
            } catch (failure: OutboxEnvelopeFailure) { Current.Failed(failure.reason) }
        }
    }

    private fun version(hash: ArtifactHash) = OutboxVersion(root, hash.hex)

    private fun <T> guarded(failed: (OutboxStorageFailure) -> T, action: () -> T): T {
        if (Thread.currentThread().isInterrupted) return failed(OutboxStorageFailure.CANCELLED)
        if (!synchronized(activeRoots) { activeRoots.add(root) }) return failed(OutboxStorageFailure.BUSY)
        try {
            val lockPath = root.resolve("outbox.lock")
            if (Files.exists(lockPath, NOFOLLOW_LINKS) && !Files.isRegularFile(lockPath, NOFOLLOW_LINKS)) {
                return failed(OutboxStorageFailure.CORRUPT)
            }
            return FileChannel.open(lockPath, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lock == null) return failed(OutboxStorageFailure.BUSY)
                lock.use { action() }
            }
        } catch (_: IOException) { return failed(OutboxStorageFailure.IO_FAILURE) }
        catch (_: IllegalArgumentException) { return failed(OutboxStorageFailure.CORRUPT) }
        finally { synchronized(activeRoots) { activeRoots.remove(root) } }
    }

    private fun map(reason: CacheFailure): OutboxStorageFailure = when (reason) {
        CacheFailure.BUSY -> OutboxStorageFailure.BUSY
        CacheFailure.CANCELLED -> OutboxStorageFailure.CANCELLED
        CacheFailure.TOO_LARGE, CacheFailure.RETENTION_LIMIT -> OutboxStorageFailure.LIMIT_EXCEEDED
        CacheFailure.CORRUPT, CacheFailure.HASH_MISMATCH -> OutboxStorageFailure.CORRUPT
        CacheFailure.IO_FAILURE -> OutboxStorageFailure.IO_FAILURE
    }

    companion object {
        /** Retained snapshots: each write adds one immutable artifact and nothing is evicted. PROVISIONAL. */
        val RETENTION = CacheRetentionLimits(maxArtifacts = 1_024, maxRetainedBytes = 64L * 1_048_576)
        private val activeRoots = HashSet<Path>()
        /** Same name rule as the cache's artifact files; a copy, pinned to the cache by an agreement test. */
        private val ARTIFACT_NAME = Regex("[0-9a-f]{64}\\.bin")
    }
}
