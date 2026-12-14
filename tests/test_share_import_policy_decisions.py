"""Fictional authorization-decision example; no service is exercised.

The documented B5/T05 boundary requires authority for each object and action.
These mock outcomes illustrate that decision only, not product enforcement.
"""

from dataclasses import dataclass
from enum import Enum, auto
import unittest


class OwnerAction(Enum):
    READ = auto()
    UPDATE = auto()


@dataclass(frozen=True)
class MockBuild:
    key: str


@dataclass(frozen=True)
class VerifiedOwnerAction:
    build_key: str
    action: OwnerAction


def owner_action_allowed(
    build: MockBuild, action: OwnerAction, verified: VerifiedOwnerAction | None
) -> bool:
    return verified == VerifiedOwnerAction(build.key, action)


class OwnerAuthorizationDecisionTest(unittest.TestCase):
    def test_owner_verification_matches_the_selected_build_and_action(self):
        build = MockBuild("sample-plan-a")
        read = VerifiedOwnerAction(build.key, OwnerAction.READ)
        update = VerifiedOwnerAction(build.key, OwnerAction.UPDATE)
        self.assertTrue(owner_action_allowed(build, OwnerAction.READ, read))
        self.assertTrue(owner_action_allowed(build, OwnerAction.UPDATE, update))
        self.assertFalse(owner_action_allowed(build, OwnerAction.UPDATE, read))
        self.assertFalse(owner_action_allowed(MockBuild("sample-plan-b"), OwnerAction.UPDATE, update))
        self.assertFalse(owner_action_allowed(build, OwnerAction.READ, None))
