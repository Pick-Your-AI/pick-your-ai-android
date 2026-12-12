package ai.pickyour.android.preview

import ai.pickyour.core.drafts.DraftStorageFailure
import org.junit.Assert.assertEquals
import org.junit.Test

class DraftLoadRecoveryMappingTest {
    @Test fun everyWriteAndQuotaReasonMapsToItsOwnRecoveryString() {
        assertEquals(R.string.draft_load_unsupported, draftLoadRecoveryMessage(DraftStorageFailure.UNSUPPORTED_VERSION))
        assertEquals(R.string.draft_load_corrupt, draftLoadRecoveryMessage(DraftStorageFailure.CORRUPT))
        assertEquals(R.string.draft_load_limit, draftLoadRecoveryMessage(DraftStorageFailure.LIMIT_EXCEEDED))
        for (reason in listOf(DraftStorageFailure.BUSY, DraftStorageFailure.IO_FAILURE, DraftStorageFailure.CANCELLED, null)) {
            assertEquals(R.string.draft_load_failed, draftLoadRecoveryMessage(reason))
        }
    }
}
