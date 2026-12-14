# Native build cache maintenance

The VLC build uses source and toolchain fingerprints to isolate incompatible
native worktrees. Repeated local builds (including agent builds) used to leave
every full tree behind. Do not remove the fingerprints.

On Linux, ordinary local VLC builds now serialize cloning, compilation, AAR
packaging and publication through .native/vlc-build.lock. Before and after a
build, managed hash-named VLC trees are pruned by last use. The defaults retain
at most two trees per VLC mode, with a soft combined 50 GiB target. The current
tree and newest tree of the other mode are protected even if they exceed the
target. Disk usage is estimated using allocated blocks (reflinks can affect
the actual free space). Monogram's independently versioned ABI AAR cache uses the same retention
policy and its existing separate lock (two keys, separate soft 5 GiB target).
An already-installed, verified Monogram AAR is reused without creating new
cache entries or measuring unrelated build trees.
The default aggregate target across managed VLC trees, Monogram AAR entries,
the local shared download pool and the default local ccache is 50 GiB.
Each cleanup measures the other scope under a nonblocking lock and uses the
remaining allowance; if another build is active, only the individual limit is
applied. The aggregate target is best-effort, not a hard filesystem quota:
protected entries and fixed working directories are never evicted to satisfy it.
Fixed native working directories are reported but not deleted. CI and explicit
VLC_BUILD_ROOT builds do not auto-prune.
Explicit roots with a managed-looking name are permanently marked caller-owned
in .native/.vlc-cache-protected and excluded from both cleanup modes. Remove
the corresponding marker only after deciding to return that tree to automatic
management.

Commands (no Android SDK required):

- ./build.sh cache-status
- ./build.sh clean-native --dry-run
- ./build.sh clean-native
- ./build.sh clean-native --all --dry-run
- ./build.sh clean-native --all

The last command removes every managed hash-named VLC build tree and Monogram
AAR cache entry, not installed AARs, fixed-path source roots or MPV headers.
A busy cache scope is skipped with a nonzero exit; the other independent scope
can still be cleaned. Rebuilding an evicted identity
requires downloading/building it again. Stop builds using older revisions,
external tools or readers of these directories before enabling the policy;
they do not participate in the new lock. Do not keep hand-edited source in a
managed cache directory; use an explicit non-managed VLC_BUILD_ROOT instead.
Do not remove the lock file or the entire .native directory during builds.

Environment:

- AMBIENT_NATIVE_CACHE_KEEP=2: max trees per mode (positive integer).
- AMBIENT_NATIVE_CACHE_TOTAL_MAX_GIB=50: aggregate managed cache target.
- AMBIENT_NATIVE_CACHE_MAX_GIB=50: individual soft size target for managed VLC trees.
- AMBIENT_MONOGRAM_CACHE_MAX_GIB=5: soft size target for Monogram AAR caches.
- AMBIENT_NATIVE_CACHE_AUTO=0: disable automatic pruning, default ccache and shared downloads.
- AMBIENT_VLC_CCACHE_ROOT: optional explicit shared compiler cache location.
  If unset, local default-root builds use .native/vlc-ccache when ccache is
  installed. Set to an empty string to disable. The existing wrapper applies
  content-based compiler checks and AMBIENT_VLC_CCACHE_MAXSIZE (750M by default)
  per component.

The pinned VLC contrib build checks source archives against its SHA512SUMS
manifests. Local default-root builds now share a content-addressed archive
pool in .native/vlc-downloads, with a default 5 GiB logical-size limit.
Only unambiguous archive basenames and bytes that match the staged pinned
SHA-512 digest are published or seeded. Existing local files are never
overwritten, no build tree shares writable archive files, and upstream
verification still runs. Git-derived archives with only a githash sidecar,
unverified downloads and unpacked/compiled dependencies are not shared.
AMBIENT_NATIVE_DOWNLOAD_CACHE=0 disables this pool;
AMBIENT_NATIVE_DOWNLOAD_MAX_GIB=5 changes its separate limit.
MPV, projectM and other fixed worktrees may contain headers required by
later stages and are not covered by this retention policy.
