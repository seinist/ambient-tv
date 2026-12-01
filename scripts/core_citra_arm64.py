"""Prepare the pinned Citra 2018 ARM64 A32 Dynarmic candidate.

Only the explicitly selected diagnostic profile may apply these changes.
The legacy x86_64 dependency, baseline, and public optimized channels stay intact.
"""
import argparse
from pathlib import Path
import subprocess

DYNA_REPO = "https://github.com/azahar-emu/dynarmic.git"
DYNA_PIN = "a46601580d5512d324104f985b5f0209dc980ddc"
DEPENDENCIES = {
    "externals/fmt": "7b273fbb541c7c9058800bc613f4291274b2d26e",
    "externals/mcl": "5fc4beaf331037649b10625736b41365defb4f50",
    "externals/oaknut": "94c726ce0338b054eb8cb5ea91de8fe6c19f4392",
    "externals/robin-map": "054ec5ad67440fcd65e0497e5a27ef31f53fcc7f",
}

# Kept as a literal so the CI regression test executes the exact generated
# CMake integration, without fetching or building the upstream dependency.
DYNARMIC_CMAKE_INTEGRATION = """# Dynarmic
if (ANDROID AND ARCHITECTURE_ARM64)
    function(ambient_add_dynarmic)
        # The old Citra uses ARM64, the modern dependency uses arm64.
        # Dynarmic declares CMake 3.12; without CMP0077 NEW its option()
        # calls discard our normal variables, including PCH OFF and W^X ON.
        # Scope the default to this function/subproject, not legacy Citra.
        set(CMAKE_POLICY_DEFAULT_CMP0077 NEW)
        set(ARCHITECTURE arm64)
        set(DYNARMIC_FRONTENDS A32)
        set(DYNARMIC_TESTS OFF)
        set(DYNARMIC_USE_BUNDLED_EXTERNALS ON)
        set(DYNARMIC_USE_PRECOMPILED_HEADERS OFF)
        set(DYNARMIC_ENABLE_NO_EXECUTE_SUPPORT ON)
        set(CMAKE_POSITION_INDEPENDENT_CODE ON)
        set(BUILD_SHARED_LIBS OFF)
        add_library(ambient_dynarmic_fmt INTERFACE)
        target_include_directories(ambient_dynarmic_fmt INTERFACE
            ${CMAKE_CURRENT_SOURCE_DIR}/ambient-dynarmic/externals/fmt/include)
        target_compile_definitions(ambient_dynarmic_fmt INTERFACE FMT_HEADER_ONLY=1)
        add_subdirectory(ambient-dynarmic)
    endfunction()
    ambient_add_dynarmic()
elseif (ARCHITECTURE_x86_64)"""


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True).strip()

def replace(root, path, old, new, count=1):
    file = root / path
    source = file.read_text()
    if source.count(old) != count:
        raise ValueError(f"{path}: expected {count} occurrences of {old[:80]!r}")
    file.write_text(source.replace(old, new))

def prepare_fastmem_tests(root):
    # The upstream tests also map guest RAM. Allocate their mapped buffers
    # with the production backing allocator, leaving ordinary host-side
    # vectors alone. Compare bytes independently of the vector allocator.
    ipc = "src/tests/core/hle/kernel/hle_ipc.cpp"
    vm = "src/tests/core/memory/vm_manager.cpp"
    for path, count in ((ipc, 6), (vm, 1)):
        replace(root, path, "std::make_shared<std::vector<u8>>",
                "std::make_shared<AmbientFastmem::MemoryBlock>", count)
        file = root / path
        source = file.read_text()
        first_include = source.index("#include ")
        file.write_text(source[:first_include] +
                        '#include "core/ambient_fastmem.h"\n' + source[first_include:])
    replace(root, ipc, "#include <catch2/catch.hpp>",
            "#include <algorithm>\n#include <catch2/catch.hpp>")
    for lhs, rhs, count in (
            ("context.GetStaticBuffer(0)", "buffer", 1),
            ("other_buffer", "buffer", 1),
            ("context.GetStaticBuffer(0)", "buffer_static", 1),
            ("other_buffer", "buffer_mapped", 1),
            ("input_buffer", "output_buffer", 2)):
        old = f"CHECK(*{rhs} == {lhs});" if rhs == "output_buffer" else f"CHECK({lhs} == *{rhs});"
        # Constructing another vector would introduce an unnecessary copy;
        # use the four-iterator overload to preserve length comparison.
        # Evaluate the static-buffer accessor only once (it may return by value).
        new = (f"{{ const auto& expected = {lhs}; "
               f"CHECK(std::equal(expected.begin(), expected.end(), "
               f"{rhs}->begin(), {rhs}->end())); }}")
        replace(root, ipc, old, new, count)


def prepare_fastmem(root, dependency):
    import shutil
    shutil.copyfile(Path(__file__).parent / "native_core_candidates/citra_fastmem.h",
                    root / "src/core/ambient_fastmem.h")
    replace(root, "src/core/memory.h", '#include "core/mmio.h"',
            '#include "core/mmio.h"\n#include "core/ambient_fastmem.h"')
    replace(root, "src/core/memory.h", "struct PageTable {",
            "struct PageTable {\n    AmbientFastmem::Arena fastmem;")
    replace(root, "src/core/memory.cpp", "        if (memory != nullptr)\n            memory += PAGE_SIZE;\n    }",
            "        if (memory != nullptr)\n            memory += PAGE_SIZE;\n    }\n"
            "    page_table.fastmem.sync(page_table.pointers, end - size, size);\n"
            "    page_table.fastmem.mapping_changed();\n"
            "    if (size && &page_table == current_page_table && Core::System::GetInstance().IsPoweredOn())\n"
            "        Core::CPU().InvalidateCacheRange((end - size) << PAGE_BITS, static_cast<size_t>(size) * PAGE_SIZE);")
    replace(root, "src/core/memory.cpp",
            "            default:\n                UNREACHABLE();\n            }\n        }\n    }\n}\n\nvoid RasterizerFlushRegion",
            "            default:\n                UNREACHABLE();\n            }\n        }\n"
            "        current_page_table->fastmem.sync(current_page_table->pointers, vaddr >> PAGE_BITS, 1);\n"
            "    }\n}\n\nvoid RasterizerFlushRegion")
    # Convert only the kernel-owned byte buffers that may be guest mapped.
    files = ("src/core/hle/kernel/memory.h", "src/core/hle/kernel/memory.cpp",
             "src/core/hle/kernel/process.h", "src/core/hle/kernel/process.cpp",
             "src/core/hle/kernel/vm_manager.h", "src/core/hle/kernel/vm_manager.cpp",
             "src/core/hle/kernel/shared_memory.h", "src/core/hle/kernel/shared_memory.cpp",
             "src/core/hle/kernel/ipc.cpp", "src/core/hle/applets/applet.h",
             "src/core/hle/applets/mint.cpp", "src/core/hle/applets/erreula.cpp",
             "src/core/hle/applets/mii_selector.cpp", "src/core/hle/applets/swkbd.cpp",
             "src/core/hle/service/ldr_ro/ldr_ro.cpp", "src/core/loader/ncch.cpp",
             "src/core/loader/elf.cpp", "src/core/loader/3dsx.cpp")
    for name in files:
        file = root / name
        source = file.read_text()
        updated = source.replace("std::shared_ptr<std::vector<u8>>",
                                 "std::shared_ptr<AmbientFastmem::MemoryBlock>").replace(
            "std::make_shared<std::vector<u8>>", "std::make_shared<AmbientFastmem::MemoryBlock>").replace(
            "const std::vector<u8>* block", "const AmbientFastmem::MemoryBlock* block")
        if updated == source:
            raise ValueError(f"Fastmem backing contract changed: {name}")
        # Include directly; no reliance on incidental include order.
        first_include = updated.index("#include ")
        updated = updated[:first_include] + '#include "core/ambient_fastmem.h"\n' + updated[first_include:]
        file.write_text(updated)
    prepare_fastmem_tests(root)
    # VMManager::Reset directly clears the page arrays, independently of
    # MapPages and of the size of its managed virtual address region.
    replace(root, "src/core/hle/kernel/vm_manager.cpp",
            "    page_table.pointers.fill(nullptr);",
            "    page_table.fastmem.reset_mappings();\n    page_table.pointers.fill(nullptr);")
    # A guest-page crossing access must not partially commit to a writable
    # mapped host page before faulting on the following page.
    file = dependency / "src/dynarmic/backend/arm64/emit_arm64_memory.cpp"
    source = file.read_text()
    marker = "    const auto [Xbase, Xoffset] = FastmemEmitVAddrLookup<bitsize>(code, ctx, Xaddr, fallback);"
    if source.count(marker) != 2:
        raise ValueError("Dynarmic fastmem boundary changed")
    file.write_text(source.replace(marker,
        "    EmitDetectMisalignedVAddr<bitsize>(code, ctx, Xaddr, fallback);\n" + marker))
    # Only ordinary/cached RAM can be safely split across guest pages.
    # Preserve the original typed MMIO dispatch for accesses starting at
    # an MMIO page. Reject mixed RAM/device or unmapped spans atomically.
    replace(root, "src/core/memory.cpp", "T Read(const VAddr vaddr) {",
            """T Read(const VAddr vaddr) {
    if (sizeof(T) > 1 && (vaddr & PAGE_MASK) > PAGE_SIZE - sizeof(T) &&
        current_page_table->attributes[vaddr >> PAGE_BITS] != PageType::Special) {
        const auto ram = [](PageType p) {
            return p == PageType::Memory || p == PageType::RasterizerCachedMemory;
        };
        std::lock_guard<std::recursive_mutex> lock(HLE::g_hle_lock);
        const auto first = current_page_table->attributes[vaddr >> PAGE_BITS];
        const auto last = current_page_table->attributes[(vaddr + static_cast<u32>(sizeof(T)-1)) >> PAGE_BITS];
        if (!AmbientFastmem::split_ram_access(ram(first), ram(last), vaddr, sizeof(T))) {
            LOG_ERROR(HW_Memory, "Unsupported cross-page Read{} @ {:08X}", sizeof(T)*8, vaddr);
            return T{};
        }
        T value{};
        auto* bytes = reinterpret_cast<u8*>(&value);
        for (size_t i = 0; i < sizeof(T); ++i)
            bytes[i] = Read<u8>(vaddr + static_cast<u32>(i));
        return value;
    }""")
    replace(root, "src/core/memory.cpp", "void Write(const VAddr vaddr, const T data) {",
            """void Write(const VAddr vaddr, const T data) {
    if (sizeof(T) > 1 && (vaddr & PAGE_MASK) > PAGE_SIZE - sizeof(T) &&
        current_page_table->attributes[vaddr >> PAGE_BITS] != PageType::Special) {
        const auto ram = [](PageType p) {
            return p == PageType::Memory || p == PageType::RasterizerCachedMemory;
        };
        std::lock_guard<std::recursive_mutex> lock(HLE::g_hle_lock);
        const auto first = current_page_table->attributes[vaddr >> PAGE_BITS];
        const auto last = current_page_table->attributes[(vaddr + static_cast<u32>(sizeof(T)-1)) >> PAGE_BITS];
        if (!AmbientFastmem::split_ram_access(ram(first), ram(last), vaddr, sizeof(T))) {
            LOG_ERROR(HW_Memory, "Unsupported cross-page Write{} @ {:08X}", sizeof(T)*8, vaddr);
            return;
        }
        const auto* bytes = reinterpret_cast<const u8*>(&data);
        for (size_t i = 0; i < sizeof(T); ++i)
            Write<u8>(vaddr + static_cast<u32>(i), bytes[i]);
        return;
    }""")

def prepare(root):
    root = root.resolve()
    dependency = root / "externals/ambient-dynarmic"
    dependency.mkdir()
    git(dependency, "init", "-q")
    git(dependency, "remote", "add", "origin", DYNA_REPO)
    git(dependency, "fetch", "--depth", "1", "origin", DYNA_PIN)
    git(dependency, "checkout", "--detach", "FETCH_HEAD")
    if git(dependency, "rev-parse", "HEAD") != DYNA_PIN:
        raise ValueError("Dynarmic pin mismatch")
    git(dependency, "submodule", "update", "--init", "--depth", "1", "--", *DEPENDENCIES)
    for path, pin in DEPENDENCIES.items():
        if git(dependency / path, "rev-parse", "HEAD") != pin:
            raise ValueError(f"Dependency pin mismatch: {path}")

    prepare_fastmem(root, dependency)
    # Runtime proof from the pinned Dynarmic dispatcher itself, not just
    # compiler flags or entry into ARM_Dynarmic::Run. No file I/O in signals.
    dispatcher = "src/dynarmic/backend/arm64/address_space.cpp"
    replace(dependency, dispatcher, "#include <cstdio>",
            "#include <cstdio>\n#include <cstdlib>\n#include <atomic>")
    replace(dependency, dispatcher, "namespace Dynarmic::Backend::Arm64 {", """namespace Dynarmic::Backend::Arm64 {
namespace {
std::atomic<bool> ambient_fault_enabled{false};
std::atomic<unsigned long long> ambient_fastmem_faults{0};
void AmbientJitDiagnostic(unsigned metric) {
    static const char* path = std::getenv("AMBIENT_JIT_DIAGNOSTICS");
    if (!path || !*path) return;
    ambient_fault_enabled.store(true, std::memory_order_relaxed);
    static std::atomic<unsigned long long> counts[3]{};
    static const char* names[] = {"compiled_blocks", "jit_cache_hits", "fastmem_blocks"};
    auto n = counts[metric].fetch_add(1, std::memory_order_relaxed)+1;
    auto faults = ambient_fastmem_faults.load(std::memory_order_relaxed);
    if ((n & (n-1)) == 0) {
        if (auto* out = std::fopen(path, "a")) {
            std::fprintf(out, "%s %llu\\n", names[metric], n);
            if (faults) std::fprintf(out, "fastmem_faults %llu\\n", faults);
            std::fclose(out);
        }
    }
}
}
""")
    replace(dependency, dispatcher, "    if (CodePtr block_entry = Get(descriptor)) {\n        return block_entry;",
            "    if (CodePtr block_entry = Get(descriptor)) {\n        AmbientJitDiagnostic(1);\n        return block_entry;")
    replace(dependency, dispatcher, "    RegisterNewBasicBlock(block, block_info);",
            "    RegisterNewBasicBlock(block, block_info);\n"
            "    AmbientJitDiagnostic(0);\n"
            "    if (!block_info.fastmem_patch_info.empty()) AmbientJitDiagnostic(2);")
    replace(dependency, dispatcher, "        const auto fc = patch_entry->second.fc;",
            "        if (ambient_fault_enabled.load(std::memory_order_relaxed))\n"
            "            ambient_fastmem_faults.fetch_add(1,std::memory_order_relaxed);\n"
            "        const auto fc = patch_entry->second.fc;")

    # Count completed direct accesses, not merely emitted sites or mappings.
    # This code is emitted only in diagnostic runs. Reserved scratch registers
    # are used after the actual access; a fault branches to the existing deferred
    # callback and never reaches the increment. Preserve NZCV using ADD/CBNZ.
    memory_emit = "src/dynarmic/backend/arm64/emit_arm64_memory.cpp"
    replace(dependency, memory_emit, "#include <optional>",
            "#include <optional>\n#include <atomic>\n#include <cstdlib>\n#include <cstdio>")
    replace(dependency, memory_emit, "namespace Dynarmic::Backend::Arm64 {\n", """namespace Dynarmic::Backend::Arm64 {
namespace {
alignas(8) std::atomic<uint64_t> ambient_direct_reads{0}, ambient_direct_writes{0};
static_assert(std::atomic<uint64_t>::is_always_lock_free);
const char* ambient_direct_path = nullptr;
unsigned ambient_direct_frames = 0;
void AmbientCountDirect(oaknut::CodeGenerator& code, bool write) {
    if (!ambient_direct_path || !*ambient_direct_path) return;
    auto* counter = write ? &ambient_direct_writes : &ambient_direct_reads;
    oaknut::Label retry;
    code.MOV(Xscratch0, reinterpret_cast<uint64_t>(counter));
    code.l(retry);
    code.LDXR(Xscratch1, Xscratch0);
    code.ADD(Xscratch1, Xscratch1, 1);
    code.STXR(Wscratch2, Xscratch1, Xscratch0);
    code.CBNZ(Wscratch2, retry);
}
}
extern "C" void ambient_fastmem_diagnostics_init() {
    ambient_direct_path = std::getenv("AMBIENT_JIT_DIAGNOSTICS");
    ambient_direct_reads.store(0,std::memory_order_relaxed);
    ambient_direct_writes.store(0,std::memory_order_relaxed);
    ambient_direct_frames = 0;
}
extern "C" void ambient_fastmem_diagnostics_flush(bool force) {
    if (!ambient_direct_path || !*ambient_direct_path) return;
    if (!force && (++ambient_direct_frames & 63) != 1) return;
    if (auto* out = std::fopen(ambient_direct_path,"a")) {
        const auto reads = ambient_direct_reads.load(std::memory_order_relaxed);
        const auto writes = ambient_direct_writes.load(std::memory_order_relaxed);
        if (reads) std::fprintf(out,"fastmem_direct_reads %llu\\n",static_cast<unsigned long long>(reads));
        if (writes) std::fprintf(out,"fastmem_direct_writes %llu\\n",static_cast<unsigned long long>(writes));
        std::fclose(out);
    }
}
""")
    for direction, write in (("Ldr", "false"), ("Str", "true")):
        access = ("    const auto fastmem_location = EmitMemory"+direction+
                  "<bitsize>(code, Rvalue->index(), Xbase, Xoffset, ordered, ShouldExt32(ctx));")
        replace(dependency, memory_emit, access, access+"\n    AmbientCountDirect(code, "+write+");")
    libretro = "src/citra_libretro/citra_libretro.cpp"
    replace(root, libretro, "void retro_init() {", """extern "C" void ambient_fastmem_diagnostics_init();
extern "C" void ambient_fastmem_diagnostics_flush(bool force);
void retro_init() {
    ambient_fastmem_diagnostics_init();""")
    replace(root, libretro, "    Log::Destroy();\n}\n\nunsigned retro_api_version()",
            "    ambient_fastmem_diagnostics_flush(true);\n    Log::Destroy();\n}\n\nunsigned retro_api_version()")
    replace(root, libretro, "    }\n}\n\nvoid* load_opengl_func(",
            "    }\n    ambient_fastmem_diagnostics_flush(false);\n}\n\nvoid* load_opengl_func(")

    # Keep Citra's old fmt target and ABI isolated from Dynarmic's newer headers.
    for path in ("CMakeLists.txt", "externals/CMakeLists.txt",
                 "src/dynarmic/CMakeLists.txt", "externals/mcl/CMakeLists.txt",
                 "externals/mcl/src/CMakeLists.txt"):
        file = dependency / path
        source = file.read_text()
        if "fmt::fmt" not in source:
            raise ValueError(f"Missing modern fmt target: {path}")
        file.write_text(source.replace("fmt::fmt", "ambient_dynarmic_fmt"))
    # Installation/export metadata is not used by this statically linked core.
    # Avoid exporting the private header-only fmt target from the legacy project.
    file = dependency / "CMakeLists.txt"
    source = file.read_text()
    marker = "include(GNUInstallDirs)\ninclude(CMakePackageConfigHelpers)"
    if source.count(marker) != 1:
        raise ValueError("Dynarmic install block changed")
    file.write_text(source.split(marker)[0])
    replace(dependency, "externals/CMakeLists.txt", "set(MCL_INSTALL ON)", "set(MCL_INSTALL OFF)")
    # With Dynarmic's PCH disabled, the pinned fmt relies on a transitive
    # <cstdlib> for malloc/free that NDK libc++ no longer provides (fixed
    # upstream in fmt 11.1 by including it directly).
    replace(dependency, "externals/fmt/include/fmt/format.h",
            "#  include <cstring>  // std::memcpy\n",
            "#  include <cstdlib>  // malloc, free\n#  include <cstring>  // std::memcpy\n")
    replace(root, "externals/CMakeLists.txt", "# Dynarmic\nif (ARCHITECTURE_x86_64)",
            DYNARMIC_CMAKE_INTEGRATION)
    replace(root, "src/core/CMakeLists.txt", "if (ARCHITECTURE_x86_64)\n    target_sources(core PRIVATE",
            """if (ARCHITECTURE_ARM64 OR ARCHITECTURE_x86_64)
    if (ARCHITECTURE_ARM64)
        target_compile_definitions(core PRIVATE AMBIENT_CITRA_ARM64_JIT=1)
    endif()
    target_sources(core PRIVATE""")
    replace(root, "src/core/core.cpp", "#ifdef ARCHITECTURE_x86_64",
            "#if defined(ARCHITECTURE_x86_64) || defined(AMBIENT_CITRA_ARM64_JIT)", 2)
    folder = "src/core/arm/dynarmic/"
    for name in ("arm_dynarmic.h", "arm_dynarmic.cpp", "arm_dynarmic_cp15.h"):
        file = root / (folder + name)
        file.write_text(file.read_text().replace("<dynarmic/A32/", "<dynarmic/interface/A32/"))
    replace(root, folder + "arm_dynarmic.h", "#include <dynarmic/interface/A32/a32.h>",
            "#include <dynarmic/interface/A32/a32.h>\n#include <dynarmic/interface/exclusive_monitor.h>")
    replace(root, folder + "arm_dynarmic.h", "    std::unique_ptr<DynarmicUserCallbacks> cb;",
            "    std::unique_ptr<DynarmicUserCallbacks> cb;\n    Dynarmic::ExclusiveMonitor monitor{1};")
    for name in ("arm_dynarmic_cp15.h", "arm_dynarmic_cp15.cpp"):
        file = root / (folder + name)
        source = file.read_text().replace("boost::optional", "std::optional").replace(
            "boost::none", "std::nullopt").replace("boost::blank{}", "std::monostate{}")
        if name.endswith(".h"):
            source = source.replace("#include <memory>", "#include <memory>\n#include <optional>\n#include <variant>")
        file.write_text(source)
    path = folder + "arm_dynarmic.cpp"
    replace(root, path, "#include <dynarmic/interface/A32/context.h>",
            '#include <array>\n#include <mutex>\n#include "core/hle/lock.h"')
    replace(root, folder + "arm_dynarmic.h", "#include <map>", "#include <map>\n#include <vector>")
    replace(root, folder + "arm_dynarmic.h", "    Memory::PageTable* current_page_table = nullptr;",
            """    Memory::PageTable* current_page_table = nullptr;
    std::map<Memory::PageTable*, uint64_t> jit_generations, jit_mapping_generations;
    std::vector<std::unique_ptr<Dynarmic::A32::Jit>> retired_jits;
    void PruneJits();""")
    replace(root, path, "    if (iter != jits.end()) {\n        jit = iter->second.get();",
            """    const uint64_t generation = current_page_table ? current_page_table->fastmem.id() : 0;
    const uint64_t mapping = current_page_table ? current_page_table->fastmem.mapping_id() : 0;
    if (iter != jits.end() && jit_generations[current_page_table] != generation) {
        // A guest syscall may change page tables while the old JIT's Run
        // is on the stack. Keep that object alive until it has unwound.
        if (iter->second->IsExecuting())
            retired_jits.emplace_back(std::move(iter->second));
        jits.erase(iter);
        iter = jits.end();
    }
    jit_generations[current_page_table] = generation;
    const bool changed_mapping = jit_mapping_generations[current_page_table] != mapping;
    jit_mapping_generations[current_page_table] = mapping;
    if (iter != jits.end()) {
        jit = iter->second.get();
        if (changed_mapping) jit->ClearCache();
        PruneJits();""")
    replace(root, path, "    jits.emplace(current_page_table, std::move(new_jit));\n}",
            """    jits.emplace(current_page_table, std::move(new_jit));
    PruneJits();
}

void ARM_Dynarmic::PruneJits() {
    for (auto iter = jit_generations.begin(); iter != jit_generations.end();) {
        auto compiled = jits.find(iter->first);
        if (AmbientFastmem::Arena::is_live(iter->second) ||
            (compiled != jits.end() && compiled->second.get() == jit)) {
            ++iter;
            continue;
        }
        if (compiled != jits.end()) {
            if (compiled->second->IsExecuting())
                retired_jits.emplace_back(std::move(compiled->second));
            jits.erase(compiled);
        }
        jit_mapping_generations.erase(iter->first);
        iter = jit_generations.erase(iter);
    }
    retired_jits.erase(std::remove_if(retired_jits.begin(), retired_jits.end(),
        [](const auto& retired) { return !retired->IsExecuting(); }), retired_jits.end());
}""")
    replace(root, path, "    jit->Run();\n}", """    // A backing allocation or rasterizer mapping can change without a page-table switch.
    if (current_page_table) {
        const auto mapping = current_page_table->fastmem.mapping_id();
        auto& seen = jit_mapping_generations[current_page_table];
        if (seen != mapping) {
            jit->ClearCache();
            seen = mapping;
        }
    }
    AmbientFastmem::note(AmbientFastmem::Counter::JitRuns);
    jit->Run();
    PruneJits();
}""")
    replace(root, path, "    current_page_table = Memory::GetCurrentPageTable();",
            """    if (jit && jit->IsExecuting() && current_page_table != Memory::GetCurrentPageTable())
        jit->HaltExecution();
    current_page_table = Memory::GetCurrentPageTable();""")
    # The current API exposes registers directly instead of A32::Context.
    # Keep FPEXC in Citra's existing interpreter-owned context.
    file = root / path
    source = file.read_text()
    start = source.index("    void Reset() override {")
    end = source.index("\n};", start)
    old = source[start:end]
    new = """    void Reset() override {
        regs = {};
        ext_regs = {};
        cpsr = fpscr = fpexc = 0;
    }

    u32 GetCpuRegister(std::size_t index) const override { return regs[index]; }
    void SetCpuRegister(std::size_t index, u32 value) override { regs[index] = value; }
    u32 GetCpsr() const override { return cpsr; }
    void SetCpsr(u32 value) override { cpsr = value; }
    u32 GetFpuRegister(std::size_t index) const override { return ext_regs[index]; }
    void SetFpuRegister(std::size_t index, u32 value) override { ext_regs[index] = value; }
    u32 GetFpscr() const override { return fpscr; }
    void SetFpscr(u32 value) override { fpscr = value; }
    u32 GetFpexc() const override { return fpexc; }
    void SetFpexc(u32 value) override { fpexc = value; }
private:
    friend class ARM_Dynarmic;
    std::array<u32, 16> regs{};
    std::array<u32, 64> ext_regs{};
    u32 cpsr{}, fpscr{}, fpexc{};"""
    replace(root, path, old, new)
    replace(root, path, "    jit->SaveContext(ctx->ctx);", """    ctx->regs = jit->Regs();
    ctx->ext_regs = jit->ExtRegs();
    ctx->cpsr = jit->Cpsr();
    ctx->fpscr = jit->Fpscr();""")
    replace(root, path, "    jit->LoadContext(ctx->ctx);", """    jit->Regs() = ctx->regs;
    jit->ExtRegs() = ctx->ext_regs;
    jit->SetCpsr(ctx->cpsr);
    jit->SetFpscr(ctx->fpscr);
    jit->ClearExclusiveState();""")
    replace(root, path, "static_cast<std::size_t>(exception), pc, MemoryReadCode(pc));",
            "static_cast<std::size_t>(exception), pc, MemoryReadCode(pc).value_or(0));")
    replace(root, path, "    config.callbacks = cb.get();\n    config.page_table = &current_page_table->pointers;",
            """    config.callbacks = cb.get();
    config.global_monitor = &monitor;
    config.processor_id = 0;
    config.arch_version = Dynarmic::A32::ArchVersion::v6K;
    config.page_table = current_page_table ? &current_page_table->pointers : nullptr;
    // Direct page-table accesses are safe for this legacy page mapping.
    // MMIO and cross-page accesses use the existing memory callbacks.
    config.detect_misaligned_access_via_page_table = 16 | 32 | 64;
    config.only_detect_misalignment_via_page_table_on_page_boundary = true;
    config.code_cache_size = 32 * 1024 * 1024;
    config.unsafe_optimizations = false;
    // Only alias-coherent, host-page-aligned backing is mapped; all other
    // guest pages fault back to the existing memory callbacks.
    if (current_page_table)
        config.fastmem_pointer = current_page_table->fastmem.ensure(current_page_table->pointers);
    config.fastmem_exclusive_access = false;""")
    # The single emulated CPU serializes guest reads/writes. Do not execute
    # compare-and-write on MMIO, rasterizer-cached pages or page-straddling data.
    marker = "    void InterpreterFallback(VAddr pc, std::size_t num_instructions) override {"
    methods = []
    for bits in (8, 16, 32, 64):
        methods.append(f"""    bool MemoryWriteExclusive{bits}(VAddr addr, std::uint{bits}_t value,
                                      std::uint{bits}_t expected) override {{
        std::lock_guard<std::recursive_mutex> lock(HLE::g_hle_lock);
        if ((addr & (sizeof(value) - 1)) != 0 ||
            !Memory::GetCurrentPageTable() ||
            !Memory::GetCurrentPageTable()->pointers[addr >> Memory::PAGE_BITS])
            return false;
        if (Memory::Read{bits}(addr) != expected)
            return false;
        Memory::Write{bits}(addr, value);
        return true;
    }}
""")
    replace(root, path, marker, "\n".join(methods) + "\n" + marker +
            "\n        AmbientFastmem::note(AmbientFastmem::Counter::InterpreterFallback);")
    replace(root, path, "        CoreTiming::AddTicks(ticks);",
            "        if (ticks) AmbientFastmem::note(AmbientFastmem::Counter::NativeTicks);\n"
            "        CoreTiming::AddTicks(ticks);")
    for bits in (8, 16, 32, 64):
        for statement in (f"return Memory::Read{bits}(vaddr);", f"Memory::Write{bits}(vaddr, value);"):
            replace(root, path, statement,
                    "AmbientFastmem::note(AmbientFastmem::Counter::MemoryCallbacks);\n        " + statement)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    prepare(parser.parse_args().root)

if __name__ == "__main__":
    main()
