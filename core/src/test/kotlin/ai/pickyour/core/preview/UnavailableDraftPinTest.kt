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

class UnavailableDraftPinTest {
    @TempDir lateinit var root: Path

    @Test fun `missing historical catalog leaves saved selection intact until exact bytes return`() {
        val mapper = ObjectMapper()
        val old = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json"))
            .use { mapper.readTree(it) as ObjectNode }
        val model = old["items"].single { it["kind"].textValue() == "model" } as ObjectNode
        model.put("version", "fictional-retired-v1").put("status", "retired")
        val oldBytes = mapper.writeValueAsBytes(old)
        fun hash(bytes: ByteArray) = ArtifactHash(MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        val oldHash = hash(oldBytes)
        val fields = PreviewDraftFields("Fictional retained draft", model["id"].textValue(),
            model["version"].textValue(), oldHash.hex)
        val draftDir = Files.createDirectory(root.resolve("draft"))
        fun draft() = PreviewDraftPersistence(LocalDraftStore(draftDir))
        val saved = (draft().save(null, fields, PreviewDraftContext(objective = "fictional objective")) as PreviewDraftSave.Saved).record
        val before = saved.baselineIdentity
        val current = old.deepCopy().put("revision", 2)
        val currentModel = current["items"].single { it["kind"].textValue() == "model" } as ObjectNode
        currentModel.put("version", "fictional-current-v2").put("status", "active")
        val currentBytes = mapper.writeValueAsBytes(current)
        val cache = VerifiedArtifactCache(Files.createDirectory(root.resolve("cache")), PreviewCatalogPinResolver.MAX_BYTES)
        assertEquals(CacheInstall.Activated(hash(currentBytes)), cache.install(hash(currentBytes), currentBytes.inputStream()))
        val browser = requireNotNull(PreviewCatalogBrowser.read(currentBytes))
        val reopened = (draft().load() as PreviewDraftLoad.Available).record
        val retained = reopened.fields
        val pin = PreviewCatalogPin(retained.selectedId!!, retained.selectedVersion!!, retained.catalogHash!!)
        val resolver = PreviewCatalogPinResolver(cache::pinned)
        assertEquals(PreviewCatalogPinResolution.Unavailable(PreviewCatalogPinProblem.SNAPSHOT_MISSING), resolver.resolve(pin, browser))
        assertEquals(fields, reopened.fields)
        assertEquals("fictional objective", reopened.contextInput.objective)
        assertEquals(before, reopened.baselineIdentity)
        assertEquals(hash(currentBytes), (cache.active() as CacheRead.Available).hash)

        assertEquals(CacheInstall.Activated(oldHash), cache.install(oldHash, oldBytes.inputStream()))
        val recovered = resolver.resolve(pin, browser) as PreviewCatalogPinResolution.Available
        assertEquals(PreviewCatalogPinSource.RETAINED_SNAPSHOT, recovered.source)
        assertEquals("fictional-retired-v1", recovered.detail.item.version)
        assertEquals("retired", recovered.detail.status)
        assertEquals(oldHash.hex, recovered.detail.snapshotHash)
        val after = (draft().load() as PreviewDraftLoad.Available).record
        assertEquals(fields, after.fields)
        assertEquals(before, after.baselineIdentity)
    }
}
