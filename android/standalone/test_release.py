import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_lite import verify_channel
from release import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.key = self.base/'test.pem'
        self.public = self.base/'channel.der'
        self.channel = self.base/'channel'
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:2048',
                        '-out', self.key], check=True, capture_output=True)
        self.assets = self.base/'assets'
        self.assets.mkdir()
        for part in ('arch', 'surface', 'tools'):
            data = part.encode()
            (self.assets/(part+'.gz')).write_bytes(data)
            (self.assets/(part+'.pin')).write_text(f'{hashlib.sha256(data).hexdigest()} 1 {len(data)}\n')

    def publish(self, version=1):
        release(self.base, version, self.key, self.channel)

    def test_signature_and_content(self):
        self.publish()
        key = self.public.read_bytes()
        self.assertEqual(verify_channel(self.channel, key), (1, {'arch':4,'surface':7,'tools':5}))
        catalog = self.channel/'channel.txt'
        signed = catalog.read_bytes()
        catalog.write_bytes(signed.replace(b'\n1\n', b'\n2\n'))
        with self.assertRaises(subprocess.CalledProcessError):
            verify_channel(self.channel, key)
        catalog.write_bytes(signed)
        layer = next(self.channel.glob('*.gz'))
        layer.write_bytes(b'X'*layer.stat().st_size)
        with self.assertRaisesRegex(ValueError, 'sha'):
            verify_channel(self.channel, key)

    def test_signed_tag(self):
        for tag in ('v1.2.3/..', 'v1.2.3\n4', 'latest'):
            with self.assertRaisesRegex(ValueError, 'tag'):
                release(self.base, 1, self.key, self.channel, tag=tag)
        release(self.base, 1, self.key, self.channel, tag='v1.2.3')
        key = self.public.read_bytes()
        self.assertEqual(verify_channel(self.channel, key, tag='v1.2.3')[0], 1)
        with self.assertRaisesRegex(ValueError, 'format'):
            verify_channel(self.channel, key, tag='v1.2.4')
        catalog = self.channel/'channel.txt'
        catalog.write_bytes(catalog.read_bytes().replace(b'v1.2.3', b'v1.2.4'))
        with self.assertRaises(subprocess.CalledProcessError):
            verify_channel(self.channel, key, tag='v1.2.4')

    def test_boundary(self):
        for v in (0, -1, 1000000000):
            with self.assertRaisesRegex(ValueError, 'number'):
                self.publish(v)
        self.key.chmod(0o644)
        with self.assertRaisesRegex(ValueError, 'private key'):
            self.publish()
        self.key.chmod(0o600)
        self.publish(999999999)
        with self.assertRaisesRegex(ValueError, 'unpublished'):
            self.publish()

    def test_wrong_key(self):
        self.public.write_bytes(b'not the pinned key')
        with self.assertRaisesRegex(ValueError, 'key changed'):
            self.publish()
        self.assertFalse(self.channel.exists())

    def test_failed_build_unpublished(self):
        (self.assets/'tools.gz').write_bytes(b'bad')
        with self.assertRaises(ValueError):
            self.publish()
        self.assertFalse(self.channel.exists())


if __name__=='__main__':
    unittest.main()
