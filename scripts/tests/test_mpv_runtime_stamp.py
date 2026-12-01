"""Per-ABI native publication and interrupted-build cache admission."""
import hashlib
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
HELPER = ROOT / 'scripts/mpv_runtime_stamp.sh'


class MpvRuntimeStampTest(unittest.TestCase):
    def test_publication(self):
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            scripts = root / 'scripts'
            scripts.mkdir()
            shutil.copyfile(HELPER, scripts / HELPER.name)
            shim = root / 'native/ambientmpv/ambientmpv.c'
            shim.parent.mkdir(parents=True)
            shim.write_text('fixture')
            (scripts / 'prepare_svp_sources.sh').write_text('printf "svp\\n"\n')
            (scripts / 'mpv_patch_hash.sh').write_text('printf "patch\\n"\n')
            a, b = root / 'arm64-v8a', root / 'armeabi-v7a'
            for dest in (a, b):
                dest.mkdir()
                for name in ('libmpv.so', 'libambientmpv.so'):
                    (dest / name).write_bytes(b'ELF fixture')
            digest = hashlib.sha256(shim.read_bytes()).hexdigest()
            program = r'''
set -euo pipefail
root=$1; a=$2; b=$3; shim=$4
. "$root/scripts/mpv_runtime_stamp.sh"
commit=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
other=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
check() { mpv_runtime_ready "$1" "$2" mpv ff "$3" svp "$shim" patch; }
reject() { if "$@"; then echo "unexpected admission: $*" >&2; exit 1; fi; }
reject check "$a" 1 "$commit"
mpv_runtime_publish "$root" "$a" 1 mpv ff "$commit"
mpv_runtime_publish "$root" "$b" 1 mpv ff "$commit"
check "$a" 1 "$commit"; check "$b" 1 "$commit"
# An ordinary partial rebuild must not inherit the previous Vulkan stamp.
mpv_runtime_invalidate "$a"; reject check "$a" 1 "$commit"; check "$b" 1 "$commit"
mpv_runtime_publish "$root" "$a" 0 mpv ff "$commit"
check "$a" 0 "$commit"; reject check "$a" 1 "$commit"; check "$b" 1 "$commit"
# A new native source revision cannot inherit the old per-ABI commit.
mpv_runtime_publish "$root" "$a" 1 mpv ff "$other"
check "$a" 1 "$other"; reject check "$a" 1 "$commit"
reject mpv_runtime_ready "$a" 1 other ff "$other" svp "$shim" patch
reject mpv_runtime_ready "$a" 1 mpv other "$other" svp "$shim" patch
reject mpv_runtime_ready "$a" 1 mpv ff "$other" svp "$shim" changed
reject mpv_runtime_ready "$a" 1 mpv ff "$other" changed "$shim" patch
reject mpv_runtime_ready "$a" 1 mpv ff "$other" svp changed patch
# Failed fingerprint generation must not publish a completed runtime.
printf 'exit 1\n' > "$root/scripts/mpv_patch_hash.sh"
mpv_runtime_invalidate "$a"
reject mpv_runtime_publish "$root" "$a" 1 mpv ff "$other"
reject check "$a" 1 "$other"; check "$b" 1 "$commit"
printf 'printf "patch\\n"\n' > "$root/scripts/mpv_patch_hash.sh"
mpv_runtime_publish "$root" "$a" 1 mpv ff "$other"; check "$a" 1 "$other"
# Missing payload must not be accepted even with matching marker values.
rm "$a/libambientmpv.so"; reject check "$a" 1 "$other"
'''
            subprocess.run(['bash', '-c', program, 'test', str(root), str(a), str(b), digest], check=True)


    def test_prepared_checkout_pins(self):
        source = (ROOT / 'scripts/build_mpv_vulkan.sh').read_text()
        preflight = source[source.index('# Refuse to label a stale prepared checkout'):source.index('bash "$ROOT/scripts/enable_mpv_audio_encoder.sh"')]
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td) / 'project'
            (root / 'scripts').mkdir(parents=True)
            (root / 'gradle').mkdir()
            shutil.copyfile(HELPER, root / 'scripts' / HELPER.name)
            shutil.copyfile(ROOT / 'scripts/pin_mpv_deps.sh', root / 'scripts/pin_mpv_deps.sh')
            checkout = pathlib.Path(td) / 'mpv-android'
            build = checkout / 'buildscripts'
            deps = build / 'deps'
            deps.mkdir(parents=True)
            env = dict(os.environ, GIT_AUTHOR_NAME='Fixture', GIT_AUTHOR_EMAIL='fixture@example.invalid',
                       GIT_COMMITTER_NAME='Fixture', GIT_COMMITTER_EMAIL='fixture@example.invalid')
            for name in ('MPV_ANDROID_REF', 'FFMPEG_REF', 'MPV_FFMPEG_BUILD_COMMIT'):
                env.pop(name, None)

            def git(repo, *args):
                return subprocess.check_output(['git', '-C', str(repo), *args], env=env,
                                               stderr=subprocess.DEVNULL, text=True).strip()

            def init(repo):
                repo.mkdir(parents=True, exist_ok=True)
                git(repo, 'init', '-q')
                git(repo, 'commit', '-q', '--allow-empty', '-m', repo.name)
                return git(repo, 'rev-parse', 'HEAD')

            mpv = init(checkout)
            ff = init(deps / 'ffmpeg')
            pins = [f'MPV_ANDROID_REF={mpv}', 'FFMPEG_REF=pinned', f'FFMPEG_COMMIT={ff}']
            for dep in ('mpv', 'libplacebo', 'dav1d', 'libass', 'freetype2'):
                pins.append(f'MPV_DEP_{dep.upper()}_COMMIT={init(deps / dep)}')
            # Model verified archive receipts; actual extraction/checksum
            # and rollback are exercised by test_mpv_tarball_pins.sh.
            archive_names = {
                'mbedtls': 'mbedtls-1.2.3.tar.bz2', 'fribidi': 'fribidi-1.2.3.tar.xz',
                'harfbuzz': 'harfbuzz-1.2.3.tar.xz', 'unibreak': 'libunibreak-1.2.3.tar.gz',
                'libxml2': 'libxml2-v1.2.3.tar.gz', 'fontconfig': 'fontconfig-1.2.3.tar.gz',
                'lua': 'lua-1.2.3.tar.gz', 'curl': 'curl-1.2.3.tar.gz',
            }
            (build / 'include').mkdir()
            (build / 'include/depinfo.sh').write_text(''.join(f'v_{d}=1.2.3\n' for d in archive_names))
            archive_digest = 'a' * 64
            for dep, archive in archive_names.items():
                (deps / dep).mkdir()
                (deps / dep / '.ambient-archive-sha256').write_text(archive_digest + '\n')
                pins.append(f'MPV_DEP_SHA256_{archive}={archive_digest}')
            props = root / 'gradle/external-versions.properties'
            props.write_text('\n'.join(pins) + '\n')
            script = 'set -euo pipefail\nROOT=$1; BUILD=$2\n' + preflight

            def run(ok, **override):
                result = subprocess.run(['bash', '-c', script, 'test', str(root), str(build)],
                                        env=dict(env, **override), capture_output=True, text=True)
                self.assertEqual(result.returncode == 0, ok, result.stderr)

            run(True)
            git(deps / 'ffmpeg', 'commit', '-q', '--allow-empty', '-m', 'new ffmpeg')
            new_ff = git(deps / 'ffmpeg', 'rev-parse', 'HEAD')
            run(False)
            run(True, FFMPEG_REF=new_ff)
            run(True, FFMPEG_REF='remote-only-ref', MPV_FFMPEG_BUILD_COMMIT=new_ff)
            run(False, FFMPEG_REF='remote-only-ref', MPV_FFMPEG_BUILD_COMMIT=ff)
            git(deps / 'ffmpeg', 'checkout', '-q', '--detach', ff)
            run(True)
            git(deps / 'libplacebo', 'commit', '-q', '--allow-empty', '-m', 'stale')
            run(False)
            old = next(p.split('=', 1)[1] for p in pins if p.startswith('MPV_DEP_LIBPLACEBO_COMMIT='))
            git(deps / 'libplacebo', 'checkout', '-q', '--detach', old)
            props.write_text('\n'.join(p for p in pins if not p.startswith('MPV_DEP_LIBPLACEBO_COMMIT=')) + '\n')
            run(False)
            props.write_text('\n'.join(pins) + '\n')
            run(False, MPV_ANDROID_REF='unknown-ref')
            run(True)
            receipt = deps / 'mbedtls/.ambient-archive-sha256'
            receipt.unlink()
            run(False)
            receipt.write_text('b' * 64 + '\n')
            run(False)
            receipt.write_text(archive_digest + '\n')
            run(True)

if __name__ == '__main__':
    unittest.main()
