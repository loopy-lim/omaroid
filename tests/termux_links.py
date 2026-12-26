from contextlib import contextmanager
import os
import shutil
from unittest import mock


@contextmanager
def hardlink_case(source, target):
    if hasattr(os, 'link'):
        os.link(source, target)
        assert source.samefile(target) and target.stat().st_nlink == 2
        yield
        return

    shutil.copyfile(source, target)
    target.chmod(source.stat().st_mode & 0o777)
    original = target.stat()

    class SimulatedHardlink:
        st_nlink = 2

        def __init__(self, info):
            self.info = info

        def __getattr__(self, name):
            return getattr(self.info, name)

    def linked(stat):
        def read(*args, **kwargs):
            info = stat(*args, **kwargs)
            return SimulatedHardlink(info) if os.path.samestat(info, original) else info
        return read

    with mock.patch.object(os, 'stat', linked(os.stat)), mock.patch.object(os, 'fstat', linked(os.fstat)):
        assert target.stat().st_nlink == 2
        yield
