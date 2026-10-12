"""Numeric Python ABI requirements must reuse matching pinned packages."""
import unittest

from tools import prepare_desktop as desktop
from tools import prepare_guest as guest


class DesktopDependencyVersionTests(unittest.TestCase):
    def resolve_python(self, installed_version, requirement="python3~3.12"):
        index = [{"P": "py3-gobject3", "V": "3.52.3-r1", "D": requirement},
                 {"P": "python3", "V": "3.12.15-r0"}]
        return desktop.resolve_desktop(index, [{"P": "python3", "V": installed_version}],
                                       ["py3-gobject3"])

    def test_numeric_tilde_reuses_matching_python_abi(self):
        try:
            resolved = self.resolve_python("3.12.15-r0")
        except guest.GuestError as error:
            self.fail(f"Matching pinned Python ABI was rejected: {error}")
        self.assertEqual([p["P"] for p in resolved], ["py3-gobject3"])

    def test_numeric_tilde_requires_complete_version_components(self):
        for version in ("3.120.1-r0", "3.13.0-r0"):
            with self.subTest(version=version), self.assertRaises(guest.GuestError):
                self.resolve_python(version)

    def test_alphabetic_tilde_requirement_remains_unsupported(self):
        with self.assertRaisesRegex(guest.GuestError, "Unsupported dependency constraint"):
            self.resolve_python("3.12.15-r0", "python3~alpha")

    def test_numeric_tilde_never_replaces_a_pinned_python_package(self):
        with self.assertRaisesRegex(guest.GuestError, "Conflicting|pinned"):
            self.resolve_python("3.11.15-r0")


if __name__ == "__main__":
    unittest.main()
