#include <aquamarine/allocator/SHM.hpp>
#include <aquamarine/backend/Backend.hpp>
#include <aquamarine/output/Output.hpp>
#include <cassert>

using namespace Aquamarine;
using namespace Hyprutils::Math;

int main() {
    SBackendImplementationOptions implementation;
    implementation.backendType = AQ_BACKEND_HEADLESS;
    auto backend = CBackend::create({implementation}, SBackendOptions{});
    auto ring = CSwapchain::create(CSHMAllocator::create(backend), backend->getImplementations().at(0));
    assert(ring->reconfigure({.length = 3, .size = {64, 48}, .format = DRM_FORMAT_ARGB8888}));
    int age = -1;
    auto failed = ring->next(&age);
    assert(failed && age == 0);
    ring->rollback();
    auto a = ring->next(&age);
    assert(a == failed && age == 0);
    a->lock();
    auto b = ring->next(&age);
    assert(b && age == 0);
    auto c = ring->next(&age);
    assert(c && age == 0);
    b->lock();
    c->lock();
    assert(!ring->next(&age));
    b->unlock();
    assert(ring->next(&age) == b && age == 2);
    assert(ring->next(&age) == b && age == 1);
    a->unlock();
    c->unlock();
    assert(ring->next(&age) == c && age == 3);
    assert(ring->next(&age) == a && age == 6);
    ring->rollback();
    assert(ring->next(&age) == a && age == 0);
    assert(ring->reconfigure({.length = 2, .size = {64, 48}, .format = DRM_FORMAT_ARGB8888}));
    assert(ring->next(&age) && age == 0);
    assert(ring->reconfigure({.length = 2, .size = {80, 60}, .format = DRM_FORMAT_ARGB8888}));
    assert(ring->next(&age) && age == 0);

    COutputState state;
    state.setBuffer(a);
    assert(state.presentationDamage(true).getExtents() == CBox(0, 0, 64, 48));
    state.addDamage(CRegion{});
    assert(state.presentationDamage(true).empty());
    assert(state.presentationDamage(false).getExtents() == CBox(0, 0, 64, 48));
    state.addDamage(CBox{-2, 5, 10, 50});
    assert(state.presentationDamage(true).getExtents() == CBox(0, 5, 8, 43));
    state.clearDamage();
    for (int i = 0; i < 9; ++i)
        state.addDamage(CBox{double(i * 3), 1, 1, 1});
    assert(state.presentationDamage(true).getRects().size() == 1);
    assert(state.presentationDamage(true).getExtents() == CBox(0, 1, 25, 1));
    state.setEnabled(true);
    assert(state.presentationDamage(true).getExtents() == CBox(0, 0, 64, 48));
}
