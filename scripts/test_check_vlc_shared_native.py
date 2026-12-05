import subprocess
import tempfile
import unittest
from pathlib import Path
import zipfile

from check_vlc_shared_native import CORE, JNI, require_exports, verify


class SharedNativeExportsTest(unittest.TestCase):
    def library(self, root, exports):
        source = root / "probe.c"
        binary = root / "probe.so"
        source.write_text("\n".join(
            f'__attribute__((visibility("default"))) void {name}(void) {{}}'
            for name in sorted(exports)
        ) + '\n__attribute__((visibility("hidden"))) void hidden_symbol(void) {}\n')
        subprocess.run(["cc", "-shared", "-fPIC", "-fvisibility=hidden", str(source), "-o", str(binary)], check=True)
        return binary.read_bytes()

    def test_requires_defined_visible_symbols_in_each_abi(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            core = self.library(root, CORE)
            jni = self.library(root, JNI)
            aar = root / "vlc.aar"
            with zipfile.ZipFile(aar, "w") as archive:
                archive.writestr("jni/arm64-v8a/libvlc.so", core)
                archive.writestr("jni/arm64-v8a/libvlcjni.so", jni)
            verify(aar, ["arm64-v8a"])
            with self.assertRaisesRegex(ValueError, "missing exports"):
                require_exports(core, {"hidden_symbol"}, "core")
            with self.assertRaises(KeyError):
                verify(aar, ["arm64-v8a", "x86_64"])

    def test_borrowed_svp_uses_one_mapping_and_optional_symbols(self):
        root = Path(__file__).resolve().parents[1]
        include = root / "native/ambientsvp/include"
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            source = path / "shared.c"
            source.write_text(r'''
#include <assert.h>
#include "ambientsvp_loader.h"
#include "ambientsvp_shared.h"
static int wrong_abi, omit_required, omit_optional, calls, opened, closed;
static uint32_t abi(void) { return wrong_abi ? 0 : AMBIENTSVP_ABI; }
static int enabled(void) { return 1; }
static void *resolve(const char *name) {
    ++calls;
    if (!strcmp(name, "ambient_svp_abi")) return (void *)abi;
    if (!strcmp(name, "ambient_svp_enabled")) return (void *)enabled;
    if (omit_required && !strcmp(name, "ambient_svp_destroy")) return NULL;
    if (omit_optional && !strcmp(name, "ambient_svp_prepare_poll")) return NULL;
    return (void *)enabled; /* Only enabled() and abi() are invoked in this fixture. */
}
void *__wrap_dlopen(const char *name, int flags) {
    (void)name; (void)flags; ++opened; return NULL;
}
int __wrap_dlclose(void *handle) {
    (void)handle; ++closed; return 0;
}
int main(void) {
    SvpApi api;
    memset(&api, 0x7f, sizeof(api));
    assert(svp_load_borrowed(&api, resolve));
    assert(!api.lib && api.borrowed_resolve == resolve && api.enabled());
    assert(api.push_fill && api.receive_visit && api.ready &&
           api.push_ahardwarebuffer && api.receive_ahardwarebuffer);
    assert(api.prepare_start && api.prepare_poll && api.prepare_cancel);
    assert(svp_symbol(&api, "ambient_svp_android_output_release"));
    assert(calls > 10 && !opened && !closed);
    svp_unload(&api);
    assert(!api.borrowed_resolve && !api.enabled && !closed);
    omit_optional = 1;
    assert(svp_load_borrowed(&api, resolve));
    assert(!api.prepare_start && !api.prepare_poll && !api.prepare_cancel);
    svp_unload(&api);
    omit_required = 1;
    assert(!svp_load_borrowed(&api, resolve));
    assert(!api.borrowed_resolve && !api.enabled);
    omit_required = 0; wrong_abi = 1;
    assert(!svp_load_borrowed(&api, resolve));
    assert(!api.borrowed_resolve && !api.enabled);
    assert(!opened && !closed);
    AmbientSharedSvp old = {.version = 1, .size = sizeof(old), .engine_abi = AMBIENTSVP_ABI};
    assert(!ambient_shared_svp_valid(&old));
    assert(!ambient_shared_svp_valid(NULL));
    return 0;
}
''')
            binary = path / "shared"
            subprocess.run(["cc", "-D_GNU_SOURCE", "-D__ANDROID__", "-std=c11",
                            "-Wall", "-Wextra", "-Werror", "-I", str(include),
                            str(source), "-Wl,--wrap=dlopen", "-Wl,--wrap=dlclose",
                            "-ldl", "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_missing_one_registration_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            data = self.library(Path(temp), {"ambient_vlc_bind_svp_v1"})
            with self.assertRaisesRegex(ValueError, "ambient_vlc_bind_pcm_v1"):
                require_exports(data, CORE, "core")


if __name__ == "__main__":
    unittest.main()
