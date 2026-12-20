package ai.pickyour.android.preview

import ai.pickyour.core.preview.FoundationChoiceGap
import ai.pickyour.core.preview.PreviewCatalogBrowser
import ai.pickyour.core.preview.PreviewCurrentFindingSummary
import ai.pickyour.core.preview.PreviewFoundationGuidance
import ai.pickyour.core.preview.PreviewLocalComponentStorage
import ai.pickyour.core.preview.PreviewObjectiveGuidance
import ai.pickyour.core.preview.PreviewSavedComponentReference
import ai.pickyour.core.preview.PreviewSavedComponentStorage
import ai.pickyour.core.preview.PreviewStoredDraft
import ai.pickyour.core.preview.PreviewWorkloadInputs
import ai.pickyour.core.preview.RequiredObjectiveInput
import android.app.Activity
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Current local input state only. Fixed/retained reports cannot become a current result here. */
internal class CurrentDraftSummarySection(
    private val activity: Activity,
    private val alive: () -> Boolean,
) : LinearLayout(activity) {
    private var closed = false
    private var generation: Any? = null
    private val source: TextView
    private val components: TextView
    /** Whether the acknowledged references are held in the on-device snapshot (Android #104, partial). */
    private val localStorage: TextView
    private val componentDetails: LinearLayout
    private var detailsRecord: PreviewStoredDraft? = null
    private var detailsExpanded = false
    private var detailsToggle: Button? = null
    private val sample: TextView
    private val objectives: TextView
    private val foundations: TextView
    private val actions: LinearLayout
    private val evaluation: TextView
    private val findings: TextView
    private class FindingBinding(val token: Any, val record: PreviewStoredDraft?, val enabled: Boolean,
        val current: () -> Boolean, val review: (String) -> Unit)
    private var findingBinding: FindingBinding? = null
    private var findingSlot = 0
    private var findingButton: Button? = null
    private var findingRecord: PreviewStoredDraft? = null
    private var findingSummary: PreviewCurrentFindingSummary? = null

    init {
        id = R.id.draft_summary
        orientation = VERTICAL
        addView(TextView(activity).apply {
            id = R.id.draft_summary_heading
            setText(R.string.draft_summary_heading)
            textSize = 22f
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        source = TextView(activity).apply {
            id = R.id.draft_summary_source
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also(::addView)
        components = TextView(activity).apply { id = R.id.draft_summary_components }.also(::addView)
        // Attached only while it has something to say, so a hidden line never joins layout or accessibility.
        localStorage = TextView(activity).apply { id = R.id.draft_summary_local_storage }
        componentDetails = LinearLayout(activity).apply { orientation = VERTICAL }.also(::addView)
        sample = TextView(activity).apply { id = R.id.draft_summary_sample }.also(::addView)
        addView(TextView(activity).apply { setText(R.string.draft_summary_selection_limits) })
        objectives = TextView(activity).apply {
            id = R.id.draft_summary_objectives
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also(::addView)
        foundations = TextView(activity).apply {
            id = R.id.draft_summary_foundations
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also(::addView)
        evaluation = TextView(activity).apply {
            id = R.id.draft_summary_evaluation
            setText(R.string.draft_summary_evaluation_unavailable)
        }.also(::addView)
        findings = TextView(activity).apply {
            id = R.id.draft_summary_findings
            visibility = View.GONE
        }.also(::addView)
        addView(TextView(activity).apply {
            id = R.id.draft_summary_cost
            setText(R.string.draft_summary_cost_unavailable)
        })
        actions = LinearLayout(activity).apply { orientation = VERTICAL }.also(::addView)
    }

    fun currentCheckStatus(text: String) { if (!closed) evaluation.text = text }

    /**
     * The completed current check for [record], or null when none is current. It is shown only while the
     * summary describes that same acknowledged record with no pending main-form edits.
     */
    fun currentFindings(record: PreviewStoredDraft?, summary: PreviewCurrentFindingSummary?) {
        if (closed) return
        findingRecord = record?.takeIf { summary != null }
        findingSummary = summary?.takeIf { record != null }
        renderFindings()
    }

    private fun literal(raw: String) = BidiFormatter.getInstance(activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        .unicodeWrap(CatalogDetailText.literal(activity, raw), TextDirectionHeuristics.LTR)

    /** Replaces only the finding-directed control; the other actions and their generation are untouched. */
    private fun renderFindings() {
        findingButton?.let { it.isEnabled = false; actions.removeView(it) }
        findingButton = null
        val binding = findingBinding
        val record = binding?.record
        val summary = findingSummary?.takeIf { record != null && findingRecord === record }
        if (binding == null || record == null || summary == null) {
            findings.text = ""
            findings.visibility = View.GONE
            return
        }
        findings.text = activity.getString(R.string.draft_summary_findings, record.revision.toString(),
            summary.failed, summary.failedErrors, summary.failedWarnings, summary.failedInfo,
            summary.unknown, summary.skipped, summary.passed)
        findings.visibility = View.VISIBLE
        val target = summary.target ?: return
        if (generation !== binding.token) return
        val button = Button(activity).apply {
            id = R.id.draft_summary_finding_action
            text = activity.getString(R.string.draft_summary_finding_action, literal(target.selectionId),
                literal(target.severity), literal(target.ruleId))
            minimumHeight = (48 * resources.displayMetrics.density + 0.5f).toInt()
            isEnabled = binding.enabled && active() && binding.current()
            setOnClickListener {
                if (isEnabled && generation === binding.token && findingButton === this && active() && binding.current() &&
                    findingRecord === record && findingSummary === summary) binding.review(target.selectionId)
            }
        }
        actions.addView(button, findingSlot.coerceIn(0, actions.childCount))
        findingButton = button
    }

    private fun active() = !closed && alive() && !activity.isFinishing && !activity.isDestroyed

    /** Retained controls never acquire a replacement generation's input or storage authority. */
    fun retireActions() {
        generation = null
        detailsToggle?.isEnabled = false
        repeat(actions.childCount) { actions.getChildAt(it).isEnabled = false }
    }

    fun close() {
        closed = true
        retireActions()
        findingBinding = null
        findingButton = null
        findingRecord = null
        findingSummary = null
        detailsRecord = null
        detailsExpanded = false
        detailsToggle = null
        componentDetails.removeAllViews()
        hideLocalStorage()
    }

    /** Inspect only this acknowledged record, including while main-form edits remain pending. */
    private fun showRecordedComponents(record: PreviewStoredDraft?, storage: PreviewSavedComponentStorage?,
        token: Any, current: () -> Boolean) {
        if (detailsRecord !== record) detailsExpanded = false
        detailsRecord = record
        detailsToggle = null
        componentDetails.removeAllViews()
        if (record == null) return
        val selections = record.components.selections
        if (selections.isEmpty()) {
            componentDetails.addView(TextView(activity).apply {
                setText(R.string.draft_summary_components_empty)
            })
            return
        }
        val toggle = Button(activity).apply {
            minimumHeight = (48 * resources.displayMetrics.density + 0.5f).toInt()
            isEnabled = active() && current()
        }.also { detailsToggle = it; componentDetails.addView(it) }
        val body = LinearLayout(activity).apply { orientation = VERTICAL }.also(componentDetails::addView)
        fun text(value: String) { body.addView(TextView(activity).apply { text = value }) }
        fun render() {
            toggle.setText(if (detailsExpanded) R.string.draft_summary_hide_components else R.string.draft_summary_show_components)
            body.removeAllViews()
            if (!detailsExpanded) return
            text(activity.getString(R.string.draft_summary_components_revision, record.revision.toString()))
            text(activity.getString(R.string.draft_summary_components_unresolved))
            text(localSnapshotLine(storage))
            for ((index, selection) in selections.withIndex()) {
                text(activity.getString(R.string.draft_summary_component_record,
                    literal(selection.id), literal(selection.kind), literal(selection.role),
                    literal(selection.catalogItemId), literal(selection.catalogItemVersion),
                    activity.getString(if (selection.enabled) R.string.draft_summary_component_enabled
                        else R.string.draft_summary_component_disabled)))
                text(activity.getString(when (storage?.states?.getOrNull(index)) {
                    PreviewLocalComponentStorage.STORED -> R.string.draft_summary_component_local_stored
                    PreviewLocalComponentStorage.NOT_STORED -> R.string.draft_summary_component_local_not_stored
                    PreviewLocalComponentStorage.UNKNOWN, null -> R.string.draft_summary_component_local_unknown
                }))
            }
        }
        toggle.setOnClickListener {
            if (toggle.isEnabled && generation === token && active() && current()) {
                detailsExpanded = !detailsExpanded
                render()
            }
        }
        render()
    }

    /** Which local snapshot the expanded records were checked against; its recorded date is metadata only. */
    private fun localSnapshotLine(storage: PreviewSavedComponentStorage?): String {
        val snapshot = storage?.snapshot
        return when {
            storage == null || !storage.loaded -> activity.getString(R.string.draft_summary_local_unknown)
            snapshot == null -> activity.getString(R.string.draft_summary_local_checked_unrecorded)
            else -> activity.getString(R.string.draft_summary_local_checked, literal(snapshot.id),
                snapshot.revision.toString(), literal(snapshot.capturedAt))
        }
    }

    /** Shown without expansion so a reference missing from this device is visible before any inspection. */
    private fun showLocalStorage(record: PreviewStoredDraft?, storage: PreviewSavedComponentStorage?) {
        val total = record?.components?.selections?.size ?: 0
        if (record == null || storage == null || total == 0) {
            hideLocalStorage()
            return
        }
        localStorage.text = when {
            !storage.loaded -> activity.getString(R.string.draft_summary_local_unknown)
            storage.notStored == 0 -> activity.resources.getQuantityString(R.plurals.draft_summary_local_all_stored,
                total, total)
            else -> activity.resources.getQuantityString(R.plurals.draft_summary_local_some_missing,
                storage.notStored, storage.notStored, total)
        }
        if (localStorage.parent == null) addView(localStorage, indexOfChild(components) + 1)
    }

    private fun hideLocalStorage() {
        localStorage.text = ""
        if (localStorage.parent === this) removeView(localStorage)
    }

    fun update(
        record: PreviewStoredDraft?,
        state: PlanningDraftState,
        inputs: PreviewWorkloadInputs,
        sampleSelected: Boolean,
        canReviewComponents: Boolean,
        current: () -> Boolean,
        reviewInputs: () -> Unit,
        reviewComponents: () -> Unit,
        reviewPlanning: () -> Unit,
        reviewSelection: (String) -> Unit = {},
        /** The exact validated on-device snapshot, or null while none is loaded; never a substitute catalog. */
        localCatalog: PreviewCatalogBrowser? = null,
    ) {
        if (closed || activity.isDestroyed) return
        retireActions()
        actions.removeAllViews()
        findingButton = null
        val token = Any().also { generation = it }
        val available = state == PlanningDraftState.UNSAVED || state == PlanningDraftState.SAVED ||
            state == PlanningDraftState.PENDING_EDITS
        val captured = record?.takeIf { state == PlanningDraftState.SAVED || state == PlanningDraftState.PENDING_EDITS }
        source.text = when {
            state == PlanningDraftState.LOADING -> activity.getString(R.string.draft_summary_loading)
            !available -> activity.getString(R.string.draft_summary_unavailable)
            captured == null -> activity.getString(R.string.draft_summary_unsaved)
            state == PlanningDraftState.PENDING_EDITS -> activity.getString(R.string.draft_summary_pending, captured.revision.toString())
            else -> activity.getString(R.string.draft_summary_saved, captured.revision.toString())
        }
        components.text = if (captured == null) activity.getString(R.string.draft_summary_components_unavailable) else {
            val selected = captured.components.selections
            activity.getString(R.string.draft_summary_component_counts,
                selected.count { it.enabled }, selected.count { !it.enabled })
        }
        val storage = captured?.let { saved ->
            PreviewSavedComponentStorage.of(localCatalog, saved.components.selections.map {
                PreviewSavedComponentReference(it.catalogItemId, it.catalogItemVersion)
            })
        }
        showLocalStorage(captured, storage)
        showRecordedComponents(captured, storage, token, current)
        sample.setText(when {
            !available -> R.string.draft_summary_sample_unavailable
            sampleSelected -> R.string.draft_summary_sample_present
            else -> R.string.draft_summary_sample_absent
        })
        val guidance = if (available) PreviewObjectiveGuidance.assess(inputs) else null
        objectives.text = when (guidance) {
            null -> activity.getString(R.string.draft_summary_objectives_unavailable)
            PreviewObjectiveGuidance.InvalidInputs -> activity.getString(R.string.objective_inputs_invalid)
            PreviewObjectiveGuidance.Answered -> activity.getString(R.string.objective_inputs_answered)
            is PreviewObjectiveGuidance.Missing -> activity.getString(R.string.objective_inputs_missing,
                guidance.inputs.joinToString(", ") { activity.getString(when (it) {
                    RequiredObjectiveInput.REGION -> R.string.workload_region
                    RequiredObjectiveInput.CURRENCY -> R.string.workload_currency
                    RequiredObjectiveInput.DATA_CLASSIFICATION -> R.string.workload_classification
                }) })
        }
        foundations.text = foundationText(captured)
        fun action(id: Int, label: Int, enabled: Boolean, navigate: () -> Unit) {
            actions.addView(Button(activity).apply {
                this.id = id
                setText(label)
                isEnabled = enabled && active() && current()
                setOnClickListener {
                    if (isEnabled && generation === token && active() && current()) navigate()
                }
            })
        }
        when (guidance) {
            PreviewObjectiveGuidance.InvalidInputs -> action(R.id.draft_summary_input_action,
                R.string.draft_summary_review_invalid, true, reviewInputs)
            is PreviewObjectiveGuidance.Missing -> action(R.id.draft_summary_input_action,
                R.string.draft_summary_next_input, true, reviewInputs)
            else -> Unit
        }
        // Ranked after a missing or invalid required input and before the generic component chooser.
        findingSlot = actions.childCount
        findingBinding = FindingBinding(token, captured?.takeIf { state == PlanningDraftState.SAVED },
            canReviewComponents, current, reviewSelection)
        renderFindings()
        action(R.id.draft_summary_component_action, R.string.draft_summary_review_components,
            canReviewComponents, reviewComponents)
        action(R.id.draft_summary_planning_action, R.string.draft_summary_review_planning,
            available, reviewPlanning)
    }

    /** Acknowledged saved selections only; pending form edits never change this line. */
    private fun foundationText(captured: PreviewStoredDraft?): String =
        when (val guidance = PreviewFoundationGuidance.assess(captured?.components?.selections)) {
            PreviewFoundationGuidance.Unavailable -> activity.getString(R.string.draft_summary_foundations_unavailable)
            PreviewFoundationGuidance.Answered -> activity.getString(R.string.draft_summary_foundations_answered,
                requireNotNull(captured).revision.toString())
            is PreviewFoundationGuidance.Missing -> activity.getString(R.string.draft_summary_foundations_missing,
                requireNotNull(captured).revision.toString(), guidance.choices.joinToString(", ") { choice ->
                    val kind = when (choice.kind) {
                        "workload" -> activity.getString(R.string.foundation_kind_workload)
                        "deployment_mode" -> activity.getString(R.string.foundation_kind_deployment_mode)
                        "model" -> activity.getString(R.string.foundation_kind_model)
                        "context_policy" -> activity.getString(R.string.foundation_kind_context_policy)
                        else -> choice.kind
                    }
                    activity.getString(when (choice.gap) {
                        FoundationChoiceGap.NOT_SELECTED -> R.string.foundation_gap_not_selected
                        FoundationChoiceGap.NOT_ENABLED -> R.string.foundation_gap_not_enabled
                        FoundationChoiceGap.NO_ENABLED_PRIMARY -> R.string.foundation_gap_no_enabled_primary
                    }, kind)
                })
        }
}
