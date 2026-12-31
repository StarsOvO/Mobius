// SPDX-License-Identifier: GPL-2.0-or-later
// Minimal operator new/delete shims for the host-clang fallback build. They
// exist only because the NDK prefab's libc++ is LTO bitcode produced by a
// newer LLVM than some aarch64 hosts can run. apjni uses std::vector/std::string
// solely through header-inline code and needs no other libc++ runtime symbols.
#include <cstddef>
#include <cstdlib>

void* operator new(std::size_t size) {
    if (void* p = std::malloc(size ? size : 1)) return p;
    std::abort();
}

void* operator new[](std::size_t size) {
    if (void* p = std::malloc(size ? size : 1)) return p;
    std::abort();
}

void operator delete(void* p) noexcept { std::free(p); }
void operator delete(void* p, std::size_t) noexcept { std::free(p); }
void operator delete[](void* p) noexcept { std::free(p); }
void operator delete[](void* p, std::size_t) noexcept { std::free(p); }
