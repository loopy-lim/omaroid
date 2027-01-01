from pathlib import Path
import shutil
import sys


def replace(path, old, new):
    text = path.read_text()
    if text.count(old) != 1:
        raise ValueError(f'unexpected Aquamarine source: {path}: {old}')
    path.write_text(text.replace(old, new))


def prepare(source, dest):
    shutil.copytree(source, dest)
    inc = dest / 'include/aquamarine'
    for path, line, addition in [
        ('backend/Backend.hpp', 'AQ_BACKEND_NULL,', 'AQ_BACKEND_ANDROID,'),
        ('allocator/Allocator.hpp', 'AQ_ALLOCATOR_TYPE_VULKAN,', 'AQ_ALLOCATOR_TYPE_ANDROID,'),
        ('output/Output.hpp', 'friend class CHeadlessOutput;', 'friend struct AndroidOutput;'),
    ]:
        replace(inc / path, line, line + '\n        ' + addition)
    impl = dest / 'src/backend/Backend.cpp'
    replace(impl, 'static const char* backendTypeToName', '''namespace Aquamarine {
    SP<IBackendImplementation> androidBackend(SP<CBackend> core);
}

static const char* backendTypeToName''')
    replace(impl, 'case AQ_BACKEND_DRM: return', 'case AQ_BACKEND_ANDROID: return "android";\n        case AQ_BACKEND_DRM: return')
    replace(impl, '    for (auto const& b : backends) {', '''    if (std::getenv("AQ_ANDROID_FD")) {
        backend->implementationOptions.clear();
        for (auto option : backends) {
            if (option.backendType == AQ_BACKEND_DRM) continue;
            if (option.backendType == AQ_BACKEND_WAYLAND) {
                option.backendType = AQ_BACKEND_ANDROID;
                option.backendRequestMode = AQ_BACKEND_REQUEST_MANDATORY;
            }
            backend->implementationOptions.push_back(option);
        }
    }
    for (auto const& b : backend->implementationOptions) {
        if (b.backendType == AQ_BACKEND_ANDROID) {
            backend->implementations.push_back(androidBackend(backend));
            continue;
        }''')
    replace(impl, '        if (b->drmFD() >= 0) {', '''        if (b->type() == AQ_BACKEND_ANDROID) {
            primaryAllocator = b->preferredAllocator();
            break;
        }
        if (b->drmFD() >= 0) {''')
    replace(impl, 'b->type() != AQ_BACKEND_DRM && b->type() != AQ_BACKEND_WAYLAND',
            'b->type() != AQ_BACKEND_DRM && b->type() != AQ_BACKEND_WAYLAND && b->type() != AQ_BACKEND_ANDROID')
    for name in ('Android.cpp', 'wire.hpp'):
        shutil.copyfile(Path(__file__).with_name(name), dest / 'src/backend' / name)


if __name__ == '__main__':
    prepare(*map(Path, sys.argv[1:]))
