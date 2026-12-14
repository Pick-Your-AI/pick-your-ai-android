"""Offline synthetic acceptance tests, independently authored from published helpers.

The lower-edge shape follows retained failure.xml (SHA-256
19be1037bcf34babd751c3749dbd7af7f5f36bdc1fa058f5e2b189a3af7a75b1).
All identities and values here are synthetic. No emulator or persistence is run.
"""

import copy
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
import xml.etree.ElementTree as ET

from test_android_emulator_smoke import (
    smoke, node, data_source_case_fixture, data_source_form_fixture,
)

TITLE = "data_source · primary · selection_" + "a" * 32
REFERENCE = "Connector secret reference"


def form(*, prefix=False, uppercase=False):
    root, viewport = data_source_form_fixture(selection_label=TITLE)
    root[0].set("resource-id", "android:id/alertTitle")
    commit = root[-1]
    commit.set("resource-id", "android:id/button1")
    if uppercase:
        commit.set("text", "COMMIT LOCAL REVISION")
    panel = node(kind="android.widget.ScrollView", box="[0,460][400,510]")
    panel.set("resource-id", "android:id/buttonPanel")
    root.remove(commit)
    panel.append(commit)
    root.append(panel)
    if prefix:
        root[0].set("bounds", "[88,102][631,183]")
        panel.set("bounds", "[46,1059][673,1161]")
        commit.set("bounds", "[312,1066][652,1161]")
        viewport.clear()
        viewport.attrib.update(node(kind="android.widget.ScrollView", box="[46,183][673,1059]").attrib)
        row = node(kind="android.widget.LinearLayout", box="[46,899][673,1059]")
        row.append(node(REFERENCE, box="[46,1020][673,1054]"))
        supply = node("Supply " + REFERENCE, "android.widget.CheckBox", box="[46,1054][673,1059]")
        supply.attrib.update(checkable="true", checked="false")
        row.append(supply)
        viewport.append(row)
    return root, viewport, commit


class DataSourceRecoveryBoundaryTest(unittest.TestCase):
    def observe(self, roots, output):
        ui = Mock(spec=smoke.Ui)
        ui.output, ui.observations = Path(output), {}
        ui.snapshot.side_effect = roots
        ui.scroll.return_value = True
        identity = {key: data_source_case_fixture()["data_source"]["initial"][key]
                    for key in ("draft_id", "selection_id", "selection_label", "selection_enabled")}
        return ui, identity

    def test_actual_uppercase_owned_commit_identity_admits_current_form(self):
        root, _, _ = form(prefix=True, uppercase=True)
        self.assertTrue(smoke.data_source_form_present(root, TITLE))

    def test_uppercase_commit_does_not_admit_unrelated_dialog_controls(self):
        for target, key, value in (
                ("commit", "resource-id", "android:id/button2"),
                ("commit", "class", "android.widget.TextView"),
                ("commit", "package", "another.application"),
                ("commit", "text", "COMMIT LOCAL REVISION NOW"),
                ("title", "text", TITLE + " extra"),
                ("title", "package", "another.application")):
            root, _, commit = form(uppercase=True)
            (commit if target == "commit" else root[0]).set(key, value)
            with self.subTest(target=target, key=key):
                self.assertFalse(smoke.data_source_form_present(root, TITLE))

    def test_global_owned_title_and_commit_duplicates_are_ambiguous(self):
        for target in ("title", "commit"):
            root, _, commit = form(uppercase=True)
            root.append(copy.deepcopy(root[0] if target == "title" else commit))
            with self.subTest(target=target), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_form_present(root, TITLE)

    def test_actual_lower_edge_prefix_is_incomplete_not_a_value(self):
        root, _, _ = form(prefix=True)
        self.assertIsNone(smoke.data_source_optional_controls(root, REFERENCE))

    def test_prefix_sweep_requires_fresh_complete_controls_and_records_only_them(self):
        partial, _, _ = form(prefix=True)
        complete, _, _ = form()
        with tempfile.TemporaryDirectory() as output:
            ui, identity = self.observe([partial, complete], output)
            result = smoke.observe_data_source(ui, identity, "initial")
            self.assertEqual(2, ui.snapshot.call_count)
            self.assertEqual(1, ui.scroll.call_count)
            self.assertFalse(result["connector_supplied"])
            self.assertEqual(smoke.DATA_SOURCE_OPTIONAL_HINT, result["connector_text"])
            raw = ET.tostring(complete, encoding="utf-8", xml_declaration=True)
            for frame in result["frames"].values():
                self.assertEqual(raw, (Path(output) / frame["path"]).read_bytes())
                self.assertEqual(hashlib.sha256(raw).hexdigest(), frame["sha256"])
            ui.tap.assert_not_called()

    def test_repeated_prefix_cannot_complete_a_receipt_or_write_value_frames(self):
        partial, _, _ = form(prefix=True)
        with tempfile.TemporaryDirectory() as output:
            ui, identity = self.observe([partial] * 4, output)
            with self.assertRaises(smoke.SmokeFailure):
                smoke.observe_data_source(ui, identity, "initial")
            self.assertEqual([], list(Path(output).iterdir()))
            ui.tap.assert_not_called()

    def test_interior_foreign_detached_and_cross_viewport_prefixes_fail_closed(self):
        for alteration in ("interior", "foreign", "detached", "cross_viewport", "interposed", "wrong_supply"):
            root, viewport, _ = form(prefix=True)
            row = viewport[0]
            if alteration == "interior":
                row[1].set("bounds", "[46,1049][673,1054]")
            elif alteration == "foreign":
                row[1].set("package", "another.application")
            elif alteration == "wrong_supply":
                row[1].set("text", "Supply another field")
            elif alteration in ("detached", "cross_viewport"):
                viewport.remove(row)
                parent = root
                if alteration == "cross_viewport":
                    parent = node(kind="android.widget.ScrollView", box="[46,183][673,1059]")
                    parent.set("enabled", "false")
                    root.append(parent)
                parent.append(row)
            else:
                row.insert(1, node("Unrelated control", box="[46,1054][673,1059]"))
            with self.subTest(alteration=alteration), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_optional_controls(root, REFERENCE)

    def test_complete_controls_cannot_be_borrowed_from_a_sibling_viewport(self):
        root, viewport, _ = form()
        row = viewport[0]
        viewport.remove(row)
        sibling = node(kind="android.widget.ScrollView", box=viewport.get("bounds"))
        sibling.set("enabled", "false")
        sibling.append(row)
        root.append(sibling)
        with tempfile.TemporaryDirectory() as output:
            ui, identity = self.observe([root], output)
            with self.assertRaises(smoke.SmokeFailure):
                smoke.observe_data_source(ui, identity, "initial")
            self.assertEqual([], list(Path(output).iterdir()))

    def test_complete_row_preserves_global_uniqueness_adjacency_and_supply_authority(self):
        for alteration in ("duplicate", "interposed", "enabled_editor"):
            root, viewport, _ = form()
            row = viewport[0]
            if alteration == "duplicate":
                root.append(copy.deepcopy(row[0]))
            elif alteration == "interposed":
                row.insert(1, node("Unrelated control"))
            else:
                row[2].set("enabled", "true")
            with self.subTest(alteration=alteration), self.assertRaises(smoke.SmokeFailure):
                smoke.data_source_optional_controls(root, REFERENCE)

    def test_uppercase_commit_must_retire_before_acknowledgment(self):
        root = ET.Element("hierarchy")
        acknowledgment = node(smoke.COMPONENT_ACKNOWLEDGMENT)
        root.append(acknowledgment)
        _, _, commit = form(uppercase=True)
        root.append(commit)
        self.assertIsNone(smoke.data_source_commit_ack(root, TITLE))
        root.remove(commit)
        self.assertIs(acknowledgment, smoke.data_source_commit_ack(root, TITLE))

    def test_reopened_receipt_still_requires_exact_values_and_selection_identity(self):
        for key, value in (("refresh_text", "61"), ("refresh_minutes", 61),
                           ("enabled", False), ("selection_enabled", True),
                           ("selection_label", TITLE + " extra")):
            receipt = data_source_case_fixture()
            receipt["data_source"]["reopened"][key] = value
            with self.subTest(key=key):
                self.assertFalse(smoke.data_source_case_passes(receipt))


if __name__ == "__main__":
    unittest.main()
