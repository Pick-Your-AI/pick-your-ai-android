package ai.pickyour.core.preview

import ai.pickyour.core.cache.*
import ai.pickyour.core.drafts.LocalDraftStore
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Local synthetic bytes only: no acquisition, rights, or reconnect claim. */
class RetainedReferenceReplacementTest {
    @TempDir lateinit var root: Path

    @Test fun `replacement leaves a retained draft reference and later edit unchanged`() {
        val mapper = ObjectMapper()
        val old = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json"))
            .use { mapper.readTree(it) as ObjectNode }
        val model = old["items"].single { it["kind"].textValue() == "model" }
        val id = model["id"].textValue()
        val version = model["version"].textValue()
        val oldBytes = mapper.writeValueAsBytes(old)
        fun hash(bytes: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val oldHash = hash(oldBytes)
        val replacement = old.deepCopy().put("revision", old["revision"].intValue() + 1)
        val items = replacement.withArray("items")
        val index = (0 until items.size()).single { items[it]["id"].textValue() == id }
        items.remove(index)
        val newBytes = mapper.writeValueAsBytes(replacement)
        val newHash = hash(newBytes)
        val cache = VerifiedArtifactCache(Files.createDirectory(root.resolve("cache")), PreviewCatalogPinResolver.MAX_BYTES,
            CacheRetentionLimits(2, (oldBytes.size + newBytes.size).toLong()))
        assertEquals(CacheInstall.Activated(oldHash), cache.install(oldHash, oldBytes.inputStream()))
        val draftDir = Files.createDirectory(root.resolve("draft"))
        fun draft() = PreviewDraftPersistence(LocalDraftStore(draftDir))
        val fields = PreviewDraftFields("Retained fictional draft", id, version, oldHash.hex)
        val initial = (draft().save(null, fields, PreviewDraftContext(objective = "first edit")) as PreviewDraftSave.Saved).record
        assertEquals(CacheInstall.Activated(newHash), cache.install(newHash, newBytes.inputStream()))
        val captured = requireNotNull(PreviewCatalogBrowser.read(newBytes))
        val reopened = (draft().load() as PreviewDraftLoad.Available).record
        val pin = PreviewCatalogPin(reopened.fields.selectedId!!, reopened.fields.selectedVersion!!, reopened.fields.catalogHash!!)
        val resolved = PreviewCatalogPinResolver(cache::pinned).resolve(pin, captured) as PreviewCatalogPinResolution.Available
        assertEquals(PreviewCatalogPinSource.RETAINED_SNAPSHOT, resolved.source)
        assertEquals(id, resolved.detail.item.id)
        assertEquals(version, resolved.detail.item.version)
        assertEquals(oldHash.hex, resolved.detail.snapshotHash)
        assertEquals(initial.baselineIdentity, reopened.baselineIdentity)
        assertEquals(fields, reopened.fields)
        val edited = (draft().save(reopened, fields, PreviewDraftContext(objective = "later edit")) as PreviewDraftSave.Saved).record
        assertEquals(PreviewDraftSave.Conflict, draft().save(initial, fields, PreviewDraftContext(objective = "stale replay")))
        val after = (draft().load() as PreviewDraftLoad.Available).record
        assertEquals(edited.baselineIdentity, after.baselineIdentity)
        assertEquals(fields, after.fields)
        assertEquals("later edit", after.contextInput.objective)
        assertEquals(newHash, (cache.active() as CacheRead.Available).hash)
    }
}
