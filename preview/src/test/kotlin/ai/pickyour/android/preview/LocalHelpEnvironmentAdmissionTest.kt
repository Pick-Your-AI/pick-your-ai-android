package ai.pickyour.android.preview

import ai.pickyour.core.configuration.ConfigurationFailure
import ai.pickyour.core.configuration.EnvironmentAdmission
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/**
 * The Help surface must show the ADMITTED environment and the admitted configuration / contract /
 * catalog-schema versions, values only from
 * [EnvironmentAdmission.SyntheticPreview]. Red on the base: Help carries no such lines.
 * The exported diagnostic report and the four pins on it stay untouched by this class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class LocalHelpEnvironmentAdmissionTest {
    private lateinit var controller: ActivityController<PreviewActivity>
    private val activity get() = controller.get()
    private val helpers = mutableListOf<LocalHelp>()

    @Before fun launch() {
        controller = Robolectric.buildActivity(PreviewActivity::class.java).setup()
        await { button(R.string.save_draft).isEnabled && button(R.string.retry_catalog).isEnabled }
    }

    @After fun close() {
        helpers.forEach(LocalHelp::close)
        controller.pause().stop().destroy()
    }

    private fun views(root: View = activity.window.decorView): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) addAll(views(root.getChildAt(index)))
    }

    private fun button(label: Int) = views().filterIsInstance<Button>().single { it.text.toString() == activity.getString(label) }

    private fun dialog() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())

    private fun text(dialog: android.app.AlertDialog = dialog()) = views(dialog.window!!.decorView)
        .filterIsInstance<TextView>().joinToString("\n") { it.text }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out waiting for the explicit UI state")
    }

    /** Opens the activity's real Help through its uniquely identified control. */
    private fun openHelp() {
        button(R.string.help_open).performClick()
        idle()
    }

    private val admitted get() = requireNotNull(EnvironmentBootstrap.read(activity) as? EnvironmentAdmission.SyntheticPreview)

    @Test fun helpShowsTheAdmittedEnvironment() {
        openHelp()
        assertTrue("admitted environment line missing",
            text().contains("Admitted environment: ${admitted.environment.name}"))
    }

    @Test fun helpShowsTheAdmittedConfigurationVersion() {
        openHelp()
        assertTrue("configuration version line missing",
            text().contains("Configuration version: ${admitted.configurationVersion}"))
    }

    @Test fun helpShowsTheAdmittedContractVersion() {
        openHelp()
        assertTrue("contract version line missing",
            text().contains("Contract version: ${admitted.contractVersion}"))
    }

    @Test fun helpShowsTheAdmittedCatalogSchemaVersion() {
        openHelp()
        assertTrue("catalog schema version line missing",
            text().contains("Configured catalog schema version: ${admitted.catalogSchemaVersion}"))
    }

    @Test fun helpShowsNothingOutsideTheAdmission() {
        openHelp()
        val shown = text()
        assertTrue("admitted environment line missing",
            shown.contains("Admitted environment: ${admitted.environment.name}"))
        for (forbidden in listOf("api_base_url", "api_version", "http", "secret", "token", "password", "null")) {
            assertFalse("forbidden text shown: $forbidden", shown.contains(forbidden))
        }
    }

    @Test fun helpOmitsAdmissionLinesWhenNoneAdmitted() {
        val help = LocalHelp(activity, { true }, {}, launch = {},
            captureEnvironmentAdmission = { EnvironmentAdmission.Rejected(ConfigurationFailure.UNKNOWN_ENVIRONMENT) })
            .also(helpers::add)
        help.show()
        idle()
        val shown = text()
        assertFalse("admission line shown without an admission", shown.contains("Configuration version:"))
        assertFalse(shown.contains("Contract version:"))
        assertFalse(shown.contains("Configured catalog schema version:"))
        assertFalse("Admitted environment shown without an admission", shown.contains("Admitted environment"))
        assertTrue(shown.contains("Remote API: not configured")) // The existing environment line remains.
    }
}