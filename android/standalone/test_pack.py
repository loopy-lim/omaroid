import io
import struct
import tarfile
import tempfile
import unittest
from pathlib import Path

from pack import Image, checked, keep


class ImageTests(unittest.TestCase):
    def test_reject_paths(self):
        for name in ['.', '..', 'x/../a', 'a//b', 'a/./b', '/abs', 'a/', '.ready', '\0', 'a'*4097]:
            with self.subTest(name=name[:24]), self.assertRaises(ValueError):
                Image(io.BytesIO()).add(name,b'')

    def test_reject_link_parent(self):
        image=Image(io.BytesIO())
        image.links['a']=b'/tmp'
        image.add('a/b',b'test')
        with self.assertRaisesRegex(ValueError,'symbolic link'):
            image.finish()

    def test_format(self):
        stream=io.BytesIO()
        image=Image(stream)
        image.add('run',b'a',True)
        image.links['data']=b'/home'
        image.finish()
        self.assertEqual(stream.getvalue(),struct.pack('>cHI',b'x',3,1)+b'runa'+struct.pack('>cHI',b'l',4,5)+b'data/home!')
        self.assertEqual(image.bytes,6)

    def test_duplicate_or_oversized(self):
        image=Image(io.BytesIO())
        image.add('data',b'one')
        with self.assertRaises(ValueError): image.add('data',b'two')
        with self.assertRaises(ValueError): image.entry('file',b'f',512*1024*1024)

    def test_archive(self):
        with tempfile.TemporaryDirectory() as d:
            src=Path(d)/'test.tar'
            with tarfile.open(src,'w') as archive:
                f=tarfile.TarInfo('./a')
                f.size=4
                archive.addfile(f,io.BytesIO(b'data'))
                link=tarfile.TarInfo('./b')
                link.type=tarfile.LNKTYPE
                link.linkname='./a'
                archive.addfile(link)
            with self.assertRaisesRegex(ValueError,'wrong input'): checked(src,'1'*64)
            stream=io.BytesIO()
            image=Image(stream)
            image.tree(src,lambda path:path)
            image.finish()
            self.assertEqual(stream.getvalue().count(b'data'),2)

    def test_guest_policy(self):
        for name in ['home/omarchy/.config/chromium-flags.conf','etc/profile.d/electron.sh','usr/bin/chromium','etc/machine-id','etc/resolv.conf',
                     'etc/pacman.d/gnupg/private-keys-v1.d/example.key','etc/pacman.d/gnupg/trustdb.gpg',
                     'etc/shadow','etc/gshadow-','etc/ssh/ssh_host_ed25519_key','var/lib/systemd/random-seed','home/user/.ssh/id_ed25519']:
            self.assertFalse(keep(name))
        for name in ['usr/lib/libutil.a','usr/lib/librt.a','usr/lib/libpthread.a','usr/include/stdio.h','usr/bin/bash','usr/share/omarchy/shell/shell.qml']:
            self.assertTrue(keep(name))


if __name__=='__main__':
    unittest.main()
