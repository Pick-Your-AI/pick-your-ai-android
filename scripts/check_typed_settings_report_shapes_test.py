"""Synthetic guard regressions; no JVM or product acceptance is inferred."""
import ast
import copy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

import yaml

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / '.github/workflows/core.yml'
GUARD_TIMEOUT_SECONDS = 10
# Required identities captured from accepted main 3628d57, not from the guard under test.
EXPECTED = {'Require typed hosting platform Core regressions': {'ai.pickyour.core.preview.PreviewHostingPlatformSettingsTest': ['allEightPresenceCombinationsAndExplicitRemovalKeepOmissionDistinct()',
                                                                                                                     'completeSettingsBudgetIncludesJsonEnvelopeAndEscapedOriginalValues()',
                                                                                                                     'configurePreservesIdentityRoleFlagsNotesExtensionsLinksAndUnrelatedContent()',
                                                                                                                     'everyNetworkChoiceAndOmissionRoundTripWithoutDefaultsOrCaseCoercion()',
                                                                                                                     'frozenReceiverRejectsNonStringFieldsAndUnrecognizedKeysWithoutTypedCoercion()',
                                                                                                                     'independentFieldErrorsAreValueFreeAndNeverExposeAPartialCommand()',
                                                                                                                     'individuallyAdmittedFieldsCannotBypassTheCombinedSettingsBudget()',
                                                                                                                     'jsonLookingRegionTextCannotInjectSettingsOrChangeItsStringType()',
                                                                                                                     'malformedUnicodeAndOverlongFieldsCannotPrepareACommand()',
                                                                                                                     'managedNoopSuppliedEmptyStaleAndDeletedAuthorityRemainDistinct()',
                                                                                                                     'opaqueAccountReferencesPreserveCasePunctuationAndFrozenFinalLfSemantics()',
                                                                                                                     'rawSecretsAndInvalidReferencesCannotSaveOrEnterBoundedTypedRecovery()',
                                                                                                                     'regionPreservesEmptyWhitespaceUnicodeControlsAndUnknownAsLiteralStrings()',
                                                                                                                     'rejectedSettingsCannotReplaceAcknowledgedRevisionOrManagedFileBytes()',
                                                                                                                     'removedSelectionCannotBeRecreatedByAPreparedHostingCommand()',
                                                                                                                     'threeOptionalFieldsUseTheExactFrozenStringPatternAndChoiceMetadata()',
                                                                                                                     'threeStringsReopenAndRoundTripThroughAnExplicitValidatedBuildCandidate()',
                                                                                                                     'unsupportedKindsStayUnchangedAndCannotSupplyHostingPreparation()']},
 'Require typed model preparation and managed storage regressions': {'ai.pickyour.core.preview.PreviewModelSettingsTest': ['authorityUserinfoAndMalformedUnicodeCannotPrepareAnySave()',
                                                                                                                           'configurePreservesIdentityRoleFlagsNotesExtensionsLinksAndUnrelatedContent()',
                                                                                                                           'currentNoopStaleAndDeletedManagedAuthorityRemainDistinct()',
                                                                                                                           'enumDisplayLabelsUnknownEmptyAndCaseAliasesAreNeverWireValues()',
                                                                                                                           'errorsInputAndPreparationDescriptionsNeverEchoSuppliedValues()',
                                                                                                                           'everyCanonicalPrecisionAndServingModeRemainIndependentOptionalChoices()',
                                                                                                                           'initialAbsenceExplicitZeroAndRemovalDoNotInventSuppliedValues()',
                                                                                                                           'legitimateUrisRemainLiteralWithoutOpeningOrCatalogCompatibilityInference()',
                                                                                                                           'managedSevenTypedValuesRoundTripThroughAnExplicitValidatedBuildCandidate()',
                                                                                                                           'numericFieldCannotInjectAnotherKeyDuplicateOrTrailingDocument()',
                                                                                                                           'numericSyntaxRejectsLocaleCoercionNonNumbersAndOversizedRepresentations()',
                                                                                                                           'opaqueCredentialReferencePreservesFrozenFindAndTerminalLfSemantics()',
                                                                                                                           'outputTokensKeepWideExactIntegersAndMathematicalIntegerAliases()',
                                                                                                                           'recoveryPrivacyClassificationDoesNotDependOnOtherFieldValidity()',
                                                                                                                           'sevenOptionalFieldsRetainExactFrozenMetadataWithoutConditionalDefaults()',
                                                                                                                           'suppliedEmptyAndWhitespaceStayInvalidForEveryTextControl()',
                                                                                                                           'temperatureAndTopPUseExactInclusiveAndExclusiveDecimalBounds()',
                                                                                                                           'untouchedAdmittedNumericNodesPreserveTheirExactScaleAndType()',
                                                                                                                           'wholeSelectionAdmissionRejectsCombinedSettingsBeyondTheExistingBudget()']},
 'Require typed model-provider preparation and managed storage regressions': {'ai.pickyour.core.preview.PreviewModelProviderSettingsTest': ['completeSettingsBudgetIncludesJsonEnvelopeAndEscapedOriginalValues()',
                                                                                                                                            'configurePreservesSelectionIdentityRoleFlagsNotesExtensionsLinksAndUnrelatedContent()',
                                                                                                                                            'credentialAliasesRawSecretsAndInvalidReferencesCannotSaveOrEnterTypedRecovery()',
                                                                                                                                            'historicalUriSettingsRemainReadableAndRequireExplicitCorrectionForNewConfiguration()',
                                                                                                                                            'individuallyAdmittedFieldsCannotBypassTheCombinedSettingsBudget()',
                                                                                                                                            'initialAbsenceSuppliedEmptyAndExplicitRemovalRemainDistinct()',
                                                                                                                                            'legitimateUriSpellingRemainsLiteralIncludingQueryFragmentAndOpaqueAtSigns()',
                                                                                                                                            'malformedUnicodeAndOverlongFieldsCannotPrepareACommand()',
                                                                                                                                            'malformedUriDoesNotMasqueradeAsRecognizedUserinfoAndCanBeCorrected()',
                                                                                                                                            'managedNoopSuppliedEmptyStaleAndDeletedAuthorityRemainDistinct()',
                                                                                                                                            'managedThreeStringsReopenAndRoundTripThroughAnExplicitValidatedBuildCandidate()',
                                                                                                                                            'opaqueCredentialReferencesPreserveCasePunctuationAndFrozenTerminalLfSemantics()',
                                                                                                                                            'privacyClassificationAndIndependentFieldErrorsDoNotDependOnOtherInputValidity()',
                                                                                                                                            'recognizedServerRegistryEncodedAndEmptyAuthorityUserinfoRejectsNewConfiguration()',
                                                                                                                                            'regionJsonLookingTextCannotSupplyAnotherKeyOrChangeItsStringType()',
                                                                                                                                            'regionPreservesWhitespaceUnicodeControlsAndOrdinaryFreeTextLiterally()',
                                                                                                                                            'rejectedSettingsCannotDispatchOrReplaceAcknowledgedRevisionAndManagedFileBytes()',
                                                                                                                                            'threeOptionalStringsUseTheExactFrozenMetadataWithoutInventedRegionConstraints()',
                                                                                                                                            'unsupportedKindsAndValueFreeDescriptionsCannotLeakOrMutateInputs()']},
 'Require typed inference preparation and managed storage regressions': {'ai.pickyour.core.preview.PreviewInferenceSettingsTest': ['absentAndExplicitNoneRemainDifferentAndRemovalTouchesOnlyItsField()',
                                                                                                                                   'bothIntegerFieldsEnforceMinimumAndRejectFractionalValuesWithoutRounding()',
                                                                                                                                   'bothIntegerFieldsKeepWideExactValuesAndMathematicalIntegerAliases()',
                                                                                                                                   'configurePreservesIdentityRoleFlagsNotesExtensionsLinksAndUnrelatedContent()',
                                                                                                                                   'currentNoopStaleAndDeletedManagedAuthorityRemainDistinct()',
                                                                                                                                   'enumDisplayLabelsUnknownEmptyCaseAndWhitespaceAliasesAreRejected()',
                                                                                                                                   'errorsStayIndependentValueFreeImmutableAndWrongKindsCannotUseThisAdapter()',
                                                                                                                                   'everyCanonicalPrecisionAndQuantizationRemainsIndependentAndOptional()',
                                                                                                                                   'fourOptionalFieldsRetainExactFrozenMetadataWithoutDefaults()',
                                                                                                                                   'malformedLocaleUnicodeNonNumbersAndRepresentationLimitsCannotPrepareACommand()',
                                                                                                                                   'numericInputCannotInjectAnAdditionalKeyDuplicateOrTrailingDocument()',
                                                                                                                                   'suppliedEmptyAndWhitespaceNeedCorrectionWithoutBecomingAbsent()',
                                                                                                                                   'typedValuesRoundTripThroughStorageAndExplicitValidatedBuildProjection()',
                                                                                                                                   'untouchedAdmittedNumericNodesPreserveTheirScaleAndType()']},
 'Require typed agent-framework preparation and managed storage regressions': {'ai.pickyour.core.preview.PreviewAgentFrameworkSettingsTest': [
        'allEightOptionalPresenceCombinationsAndExplicitRemovalRemainDistinct()',
        'allThreeFieldsKeepWideExactIntegersAndMathematicalIntegerAliases()',
        'allThreeFieldsUseFrozenMinimumWithoutAnInventedRelativeLimit()',
        'canonicalRejectionCannotReplaceAcknowledgedStorage()',
        'completeSelectionAdmissionUsesFinalSiblingRemovalOrShrink()',
        'completeSelectionBudgetRejectsOtherwiseValidGrowth()',
        'configurePreservesCompleteSelectionAndUnrelatedDraftData()',
        'existingParserAndControlBudgetsRemainFieldErrors()',
        'fieldsMatchTheOptionalFrozenTypesAndBoundsWithoutAddedRelations()',
        'independentErrorsDoNotPublishPartialSettings()',
        'jsonSurroundingWhitespaceIsAcceptedAndNormalizedForEachNumericControl()',
        'managedNoopAcknowledgmentStaleAndDeletedAuthorityRemainDistinct()',
        'numericControlsRejectInjectedKeysDuplicatesAndTrailingDocuments()',
        'numericSyntaxRejectsCoercionFractionsAndMalformedUnicode()',
        'suppliedBlankNumbersNeedCorrectionRatherThanRemoval()',
        'typedValuesRoundTripThroughManagedStorageAndExplicitFrozenBuildProjection()',
        'untouchedAdmittedNumericNodesRetainClassAndScale()',
        'wrongKindsAndDiagnosticDescriptionsRemainValueFree()']}}
EXACT = frozenset(['Require typed hosting platform Core regressions', 'Require typed agent-framework preparation and managed storage regressions'])
# Each guard's own diagnostics, so a rejection case is pinned to the check meant to reject it.
DIAGNOSTICS = {
    'Require typed hosting platform Core regressions': {
        'suite': 'Wrong typed hosting platform regression report',
        'identity': 'Missing, unexpected or repeated typed hosting platform regression',
        'totals': 'Typed hosting platform result totals do not match passing execution',
    },
    'Require typed model preparation and managed storage regressions': {
        'suite': 'Wrong typed model regression suite',
        'identity': 'Missing or repeated typed model regression',
        'totals': 'Typed model totals do not match passing execution',
    },
    'Require typed model-provider preparation and managed storage regressions': {
        'suite': 'Wrong typed model-provider regression suite',
        'identity': 'Missing or repeated typed model-provider regression',
        'totals': 'Typed model-provider totals do not match passing execution',
    },
    'Require typed inference preparation and managed storage regressions': {
        'suite': 'Wrong typed inference regression suite',
        'identity': 'Missing or repeated typed inference regression',
        'totals': 'Typed inference totals do not match passing execution',
    },
    'Require typed agent-framework preparation and managed storage regressions': {
        'suite': 'Wrong typed agent-framework regression report',
        'identity': 'Missing, unexpected or repeated typed agent-framework regression',
        'totals': 'Typed agent-framework totals do not match passing execution',
    },
}


def extract(workflow, name):
    steps = [step for step in workflow['jobs']['core']['steps'] if step.get('name') == name]
    if len(steps) != 1:
        raise RuntimeError('Expected exactly one named Core guard')
    lines = steps[0]['run'].splitlines()
    marker = lines[0].removeprefix("python - <<'").removesuffix("'")
    if lines[0] != "python - <<'" + marker + "'" or lines[-1] != marker:
        raise RuntimeError('Unexpected guard entry point')
    return '\n'.join(lines[1:-1]) + '\n'


class TypedSettingsReportShapesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if DIAGNOSTICS.keys() != EXPECTED.keys():
            raise RuntimeError('Every guard needs its own diagnostics')
        cls.workflow = yaml.safe_load(WORKFLOW.read_text())
        cls.bodies = {name: extract(cls.workflow, name) for name in EXPECTED}

    def report(self, name):
        qualified, methods = next(iter(EXPECTED[name].items()))
        root = ET.Element('testsuite', name=qualified, tests=str(len(methods)), failures='0', errors='0', skipped='0', time='0.125', timestamp='2026-01-01T00:00:00', hostname='synthetic')
        ET.SubElement(root, 'properties')
        for method in methods:
            ET.SubElement(root, 'testcase', name=method, classname=qualified, time='0.001')
        return root

    def run_guard(self, name, report):
        with tempfile.TemporaryDirectory(prefix='android-report-shape-') as directory:
            target = Path(directory) / 'core/build/test-results/test'
            target.mkdir(parents=True)
            qualified = next(iter(EXPECTED[name]))
            if report is not None:
                ET.ElementTree(report).write(target / ('TEST-' + qualified + '.xml'), encoding='utf-8')
            command = [sys.executable, *(['-O'] if sys.flags.optimize else []), '-c', self.bodies[name]]
            return subprocess.run(command, cwd=directory, text=True, capture_output=True, timeout=GUARD_TIMEOUT_SECONDS)

    def test_required_methods_remain_exactly_the_recorded_contract(self):
        for name, expected in EXPECTED.items():
            with self.subTest(guard=name):
                parsed = ast.parse(self.bodies[name])
                actual = next(ast.literal_eval(node.value) for node in parsed.body if isinstance(node, ast.Assign) and any(isinstance(target, ast.Name) and target.id == 'required' for target in node.targets))
                self.assertEqual(actual, {key: set(value) for key, value in expected.items()})

    def test_plain_reports_and_inert_gradle_metadata_pass(self):
        for name in EXPECTED:
            for metadata in (False, True):
                with self.subTest(guard=name, metadata=metadata):
                    report = self.report(name)
                    if metadata:
                        ET.SubElement(report.find('properties'), 'property', name='synthetic', value='literal')
                        ET.SubElement(report, 'system-out').text = 'literal <failure> is inert log text'
                        ET.SubElement(report, 'system-err').text = 'synthetic diagnostic'
                        ET.SubElement(report.find('testcase'), 'system-out').text = 'test diagnostic'
                    result = self.run_guard(name, report)
                    self.assertEqual(result.returncode, 0, result.stderr)

    def test_exact_and_subset_attendance_policies_are_preserved(self):
        for name in EXPECTED:
            with self.subTest(guard=name):
                report = self.report(name)
                ET.SubElement(report, 'testcase', name='additionalPassingSourceCase()', classname=report.attrib['name'], time='0')
                report.set('tests', str(int(report.attrib['tests']) + 1))
                result = self.run_guard(name, report)
                self.assertEqual(result.returncode == 0, name not in EXACT, result.stderr)

    def test_missing_duplicate_and_foreign_identities_reject(self):
        for name in EXPECTED:
            for change in ('missing', 'duplicate', 'foreign', 'wrong-name'):
                with self.subTest(guard=name, change=change):
                    report = self.report(name)
                    case = report.find('testcase')
                    if change == 'missing': report.remove(case)
                    if change == 'duplicate': report.append(copy.deepcopy(case))
                    if change == 'foreign': case.set('classname', 'synthetic.foreign')
                    if change == 'wrong-name': report.set('name', 'synthetic.foreign')
                    if change in ('missing', 'duplicate'):
                        report.set('tests', str(len(report.findall('testcase'))))
                    result = self.run_guard(name, report)
                    self.assertNotEqual(result.returncode, 0)
                    kind = 'identity' if change in ('missing', 'duplicate') else 'suite'
                    self.assertIn(DIAGNOSTICS[name][kind], result.stderr)

    def test_root_unknown_and_nested_result_shapes_reject(self):
        for name in EXPECTED:
            for change in ('wrong-root', 'suite-failure', 'suite-error', 'suite-skipped', 'case-failure', 'case-error', 'case-skipped', 'aborted', 'nested-failure', 'hidden-case', 'unknown-wrapper', 'properties-failure', 'output-failure', 'case-output-failure'):
                with self.subTest(guard=name, change=change):
                    report = self.report(name)
                    case = report.find('testcase')
                    if change == 'wrong-root': report.tag = 'not-testsuite'
                    if change.startswith('suite-'): ET.SubElement(report, change.removeprefix('suite-'))
                    if change.startswith('case-') and change != 'case-output-failure': ET.SubElement(case, change.removeprefix('case-'))
                    if change == 'aborted': ET.SubElement(case, 'aborted')
                    if change == 'nested-failure': ET.SubElement(ET.SubElement(case, 'wrapper'), 'failure')
                    if change == 'hidden-case': ET.SubElement(ET.SubElement(report, 'wrapper'), 'testcase')
                    if change == 'unknown-wrapper': ET.SubElement(report, 'wrapper')
                    if change == 'properties-failure': ET.SubElement(ET.SubElement(report.find('properties'), 'property', name='synthetic', value='literal'), 'failure')
                    if change == 'output-failure': ET.SubElement(ET.SubElement(report, 'system-out'), 'failure')
                    if change == 'case-output-failure': ET.SubElement(ET.SubElement(case, 'system-out'), 'failure')
                    self.assertNotEqual(self.run_guard(name, report).returncode, 0)

    def test_missing_or_malformed_counters_and_unknown_attributes_reject(self):
        for name in EXPECTED:
            for change in ('missing-tests', 'missing-failures', 'missing-errors', 'missing-skipped', 'negative-zero', 'signed-zero', 'float', 'wrong-total', 'root-attribute', 'case-attribute', 'properties-attribute', 'output-attribute'):
                with self.subTest(guard=name, change=change):
                    report = self.report(name)
                    if change.startswith('missing-'): report.attrib.pop(change.removeprefix('missing-'))
                    if change == 'negative-zero': report.set('errors', '-0')
                    if change == 'signed-zero': report.set('failures', '+0')
                    if change == 'float': report.set('tests', '1.0')
                    if change == 'wrong-total': report.set('tests', '0')
                    if change == 'root-attribute': report.set('aborted', 'true')
                    if change == 'case-attribute': report.find('testcase').set('status', 'skipped')
                    if change == 'properties-attribute': report.find('properties').set('result', 'failed')
                    if change == 'output-attribute': ET.SubElement(report, 'system-out', result='failed')
                    result = self.run_guard(name, report)
                    self.assertNotEqual(result.returncode, 0)
                    if change == 'wrong-total':
                        self.assertIn(DIAGNOSTICS[name]['totals'], result.stderr)

    def test_missing_report_is_not_a_success(self):
        for name in EXPECTED:
            with self.subTest(guard=name):
                self.assertNotEqual(self.run_guard(name, None).returncode, 0)

    def test_case_sensitive_step_selection_cannot_collide_with_other_heredocs(self):
        for name in EXPECTED:
            with self.subTest(guard=name):
                workflow = copy.deepcopy(self.workflow)
                workflow['jobs']['core']['steps'].insert(0, {'name': name.lower(), 'run': "python - <<'PYMODEL'\nraise SystemExit(0)\nPYMODEL\n"})
                workflow['jobs']['preview-collision'] = {'steps': [{'name': name, 'run': "python - <<'PYMODEL'\nraise SystemExit(0)\nPYMODEL\n"}]}
                self.assertEqual(extract(workflow, name), self.bodies[name])


if __name__ == '__main__':
    unittest.main()
