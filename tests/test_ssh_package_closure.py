"""Alpine negative dependencies must be checked while adding an SSH client."""
import unittest
from tools import prepare_desktop as desktop
from tools.prepare_guest import GuestError


class SshPackageClosureTests(unittest.TestCase):
    def test_client_conflict_marker_is_not_an_install_requirement(self):
        index = [
            {"P": "openssh-client-default", "V": "10", "D": "openssh-common=10 !openssh-client-krb5"},
            {"P": "openssh-common", "V": "10", "D": "so:libc.so"},
        ]
        result = desktop.resolve_desktop(index, [{"P": "musl", "V": "1", "p": "so:libc.so"}],
                                         ["openssh-client-default"])
        self.assertEqual([r["P"] for r in result], ["openssh-client-default", "openssh-common"])

    def test_existing_conflicting_client_is_rejected(self):
        index = [{"P": "client", "V": "10", "D": "!krb-client"}]
        with self.assertRaisesRegex(GuestError, "Conflicting negative dependency"):
            desktop.resolve_desktop(index, [{"P": "krb-client", "V": "10"}], ["client"])

    def test_later_selected_provider_cannot_bypass_conflict(self):
        index = [{"P": "client", "V": "10", "D": "!krb-client helper"},
                 {"P": "helper", "V": "10", "p": "krb-client=10"}]
        with self.assertRaisesRegex(GuestError, "Conflicting negative dependency"):
            desktop.resolve_desktop(index, [], ["client"])

    def test_version_specific_conflict_preserves_unaffected_pinned_package(self):
        index = [{"P": "client", "V": "10", "D": "!library=1"}]
        self.assertEqual(desktop.resolve_desktop(index, [{"P": "library", "V": "2"}], ["client"]), index)
        with self.assertRaisesRegex(GuestError, "Conflicting negative dependency"):
            desktop.resolve_desktop(index, [{"P": "library", "V": "1"}], ["client"])


if __name__ == "__main__":
    unittest.main()
