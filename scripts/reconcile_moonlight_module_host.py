#!/usr/bin/env python3
"""Apply/check the module integration at the final Moonlight merge boundary.

Only exact reviewed anchors are replaced. No native optimization code is
copied or modified. A changed anchor requires reconciliation, not guessing.
"""
import argparse
from pathlib import Path

PROBE = "com.ambient.tv.modules.MoonlightModuleAvailability"
FEATURE = "com.ambient.tv.moonlight.MoonlightFeature"
CHANGES = {
    "scripts/fetch_moonlight_sources.sh": [
        ('    printf \'Moonlight %s (%s) already prepared\\n\' "$TAG" "$REF"',
         '    python3 "$ROOT/scripts/patch_moonlight_module_loader.py" "$DEST"\n'
         '    printf \'Moonlight %s (%s) already prepared\\n\' "$TAG" "$REF"'),
        ('# Swap in the prepared tree only after every check passed.',
         'python3 "$ROOT/scripts/patch_moonlight_module_loader.py" "$WORK"\n'
         '# Swap in the prepared tree only after every check passed.'),
    ],
    "app/src/main/java/com/ambient/tv/moonlight/MoonlightFeature.kt": [
        ("val nativeAvailable: Boolean get() = BuildConfig.MOONLIGHT_NATIVE",
         f"val nativeAvailable: Boolean get() = {PROBE}.isAvailable"),
        ("val setupAvailable: Boolean get() = BuildConfig.MOONLIGHT_EXPERIMENTAL",
         "val setupAvailable: Boolean get() = BuildConfig.MOONLIGHT_EXPERIMENTAL && "
         "(!BuildConfig.MOONLIGHT_NATIVE || nativeAvailable)"),
    ],
    "app/src/main/java/com/ambient/tv/AmbientTvApplication.kt": [
        # Probe the selected core (bundled or module) on IO before the provider gate.
        (f"        if ({FEATURE}.nativeAvailable) {{\n"
         "            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {\n",
         "        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {\n"
         f"            if ({PROBE}.probe()) {{\n"),
    ],
    "app/src/main/java/com/ambient/tv/ui/moonlight/MoonlightStreamActivity.kt": [
        ("if (!BuildConfig.MOONLIGHT_NATIVE || hostId == null || appId <= 0)",
         f"if (!{FEATURE}.nativeAvailable || hostId == null || appId <= 0)"),
    ],
    "app/src/moonlight/java/com/ambient/tv/moonlight/MoonlightStreamEngine.kt": [
        ("if (!surface.isValid || appId <= 0 || !prefs.moonlightEnabled) {",
         "if (!MoonlightFeature.nativeAvailable || !surface.isValid || appId <= 0 || !prefs.moonlightEnabled) {"),
    ],
    "app/src/moonlight/java/com/ambient/tv/moonlight/MoonlightSystemTransport.kt": [
        ("    val available = true",
         "    val available: Boolean get() = MoonlightFeature.nativeAvailable\n"
         "    private fun requireAvailable() { check(available) { \"Moonlight module unavailable\" } }"),
        ("    fun newPairingPin(): String = backend.pairingPin()",
         "    fun newPairingPin(): String { requireAvailable(); return backend.pairingPin() }"),
        ("    suspend fun pair(hostId: String, pin: String): MoonlightPairResult = backend.pair(hostId, pin)",
         "    suspend fun pair(hostId: String, pin: String): MoonlightPairResult =\n"
         "        if (available) backend.pair(hostId, pin) else MoonlightPairResult.Unavailable"),
        ("    suspend fun applications(hostId: String): MoonlightAppCatalog = backend.loadApplications(hostId)",
         "    suspend fun applications(hostId: String): MoonlightAppCatalog {\n"
         "        requireAvailable(); return backend.loadApplications(hostId)\n"
         "    }"),
        ("    suspend fun verify(hostId: String): String = backend.verifiedHost(hostId).identity",
         "    suspend fun verify(hostId: String): String {\n"
         "        requireAvailable(); return backend.verifiedHost(hostId).identity\n"
         "    }"),
        ("    suspend fun proof(hostId: String): MoonlightHostProof = backend.verifiedHost(hostId).let {\n"
         "        MoonlightHostProof(it.identity, it.runningAppId)\n"
         "    }",
         "    suspend fun proof(hostId: String): MoonlightHostProof {\n"
         "        requireAvailable()\n"
         "        val host = backend.verifiedHost(hostId)\n"
         "        return MoonlightHostProof(host.identity, host.runningAppId)\n"
         "    }"),
        ("    suspend fun artwork(hostId: String, appId: Int): ByteArray = backend.loadArtwork(hostId, appId)",
         "    suspend fun artwork(hostId: String, appId: Int): ByteArray {\n"
         "        requireAvailable(); return backend.loadArtwork(hostId, appId)\n"
         "    }"),
        # Owner-scoped browse/pairing paths share the same module gate.
        ("    internal fun pairingOwner(hostId: String): MoonlightPairingOwner? = backend.pairingOwner(hostId)",
         "    internal fun pairingOwner(hostId: String): MoonlightPairingOwner? =\n"
         "        if (available) backend.pairingOwner(hostId) else null"),
        ("    internal suspend fun pair(owner: MoonlightPairingOwner, pin: String): MoonlightPairResult = backend.pair(owner, pin)",
         "    internal suspend fun pair(owner: MoonlightPairingOwner, pin: String): MoonlightPairResult =\n"
         "        if (available) backend.pair(owner, pin) else MoonlightPairResult.Unavailable"),
        ("    internal suspend fun applications(owner: MoonlightBrowseOwner): MoonlightAppCatalog =\n"
         "        backend.loadApplications(backend.verifiedHost(owner))",
         "    internal suspend fun applications(owner: MoonlightBrowseOwner): MoonlightAppCatalog {\n"
         "        requireAvailable(); return backend.loadApplications(backend.verifiedHost(owner))\n"
         "    }"),
        ("    internal suspend fun proof(owner: MoonlightBrowseOwner): MoonlightHostProof = backend.verifiedHost(owner).let {\n"
         "        MoonlightHostProof(it.identity, it.runningAppId)\n"
         "    }",
         "    internal suspend fun proof(owner: MoonlightBrowseOwner): MoonlightHostProof {\n"
         "        requireAvailable()\n"
         "        val host = backend.verifiedHost(owner)\n"
         "        return MoonlightHostProof(host.identity, host.runningAppId)\n"
         "    }"),
        ("    internal suspend fun artwork(owner: MoonlightBrowseOwner, appId: Int): ByteArray =\n"
         "        backend.loadArtwork(owner, appId)",
         "    internal suspend fun artwork(owner: MoonlightBrowseOwner, appId: Int): ByteArray {\n"
         "        requireAvailable(); return backend.loadArtwork(owner, appId)\n"
         "    }"),
        ("    suspend fun quitRemoteApp(hostId: String, expectedAppId: Int): Boolean = backend.quitRemoteApp(hostId, expectedAppId)",
         "    suspend fun quitRemoteApp(hostId: String, expectedAppId: Int): Boolean =\n"
         "        available && backend.quitRemoteApp(hostId, expectedAppId)"),
    ],
    "app/src/main/java/com/ambient/tv/ui/moonlight/MoonlightSettingsViewModel.kt": [
        ("    private var pairJob: Job? = null",
         "    private var pairJob: Job? = null\n\n"
         "    init {\n"
         "        viewModelScope.launch {\n"
         "            com.ambient.tv.modules.SystemModuleAvailability.states.collect {\n"
         "                mutable.update { it.copy(nativeAvailable = transport.available) }\n"
         "            }\n"
         "        }\n"
         "    }"),
    ],
}


def reconcile(root, check=False):
    updates = {}
    for relative, changes in CHANGES.items():
        path = root / relative
        if not path.is_file() or path.is_symlink():
            raise ValueError(f"Final Moonlight source not present: {relative}")
        content = path.read_text()
        original = content
        for before, after in changes:
            applied = content.count(after)
            original_count = content.count(before)
            # Some replacements include the old anchor (e.g. prepended calls).
            # An extra unpatched copy is drift, even if a patched copy exists.
            if applied == 1 and original_count == after.count(before):
                continue
            if check or applied or original_count != 1:
                raise ValueError(f"Moonlight integration anchor requires review: {relative}: {before[:80]}")
            content = content.replace(before, after, 1)
        if original != content:
            updates[path] = content
    # Validate all anchors before editing any file.
    for path, content in updates.items():
        path.write_text(content)
    return len(updates)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    print(f"Moonlight integration: {reconcile(args.root, args.check)} updated files")
