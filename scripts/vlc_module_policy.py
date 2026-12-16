#!/usr/bin/env python3
"""Which LibVLC features Ambient TV builds, and a check of the linked plugin set.

Ambient TV only plays media through LibVLC. It never streams out, transcodes,
casts, discovers servers, or opens SMB/NFS/SFTP shares, archives, DVDs or Blu-rays
with VLC: network shares are served to every player over Ambient TV's own local
HTTP server, and shared links are restricted to http(s). These configure switches
remove those plugins (and their contrib libraries) from libvlc.so. Decoders,
demuxers, subtitles, audio/video filters, RTSP/RTP/UDP and teletext stay.

libvlcjni links every plugin archive found in the install tree, so the check also
fails on stale archives left behind by an earlier, fuller build.

libvlcjni's build scripts enable some of these features explicitly; a later
--enable-X on the configure line overrides an earlier --disable-X, so `rewrite`
turns those explicit enables into disables in the staged libvlcjni scripts.

Usage:
  vlc_module_policy.py flags
  vlc_module_policy.py rewrite LIBVLCJNI_BUILDSYSTEM_DIR
  vlc_module_policy.py check PLUGIN_DIR [PLUGIN_DIR...]
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

# VLC 4 configure switches (configure.ac / m4/with_pkg.m4 of the pinned VLC_REF).
DISABLED_FEATURES = (
    "--disable-sout",       # stream output, muxers, access outputs, encoders, Chromecast
    "--disable-lua",        # playlist/meta/extension scripts
    "--disable-upnp",       # UPnP discovery
    "--disable-microdns",   # mDNS discovery
    "--disable-smb2",       # smb:// access
    "--disable-dsm",        # SMB1 access and discovery
    "--disable-nfs",        # nfs:// access
    "--disable-sftp",       # sftp:// access
    "--disable-archive",    # media inside archives
    "--disable-dvdnav",     # DVD menus
    "--disable-dvdread",    # DVD titles
    "--disable-bluray",     # Blu-ray discs and folders
    "--disable-rist",       # RIST input/output
)

# Plugins that the switches above must have removed from the link.
FORBIDDEN = re.compile(
    r"stream_out_\w+|access_output_\w+|access_http_put|mux_\w+|demux_chromecast|x26[245]\w*|twolame|shine|"
    r"rtpvideo|edummy|lua|upnp|microdns|smb2|dsm|nfs|sftp|archive|dvdnav|dvdread|libbluray|rist"
)

# Plugins Ambient TV's VLC playback relies on; their absence means a switch went too far.
REQUIRED = frozenset({
    "avcodec", "avformat", "mediacodec", "adaptive", "http", "https", "ts", "mkv", "mp4",
    "es", "playlist", "subsdec", "libass", "freetype", "webvtt", "ttml", "dvbsub", "telx",
    "zvbi", "deinterlace", "android_audiotrack", "placebo_vk", "live555", "rtp", "udp",
    "visual", "spudec", "equalizer", "scaletempo",
})

PLUGIN = re.compile(r"^lib(\w+)_plugin\.a$")


def plugin_names(directories: list[Path]) -> dict[Path, set[str]]:
    result = {}
    for directory in directories:
        if not directory.is_dir():
            raise SystemExit(f"Missing VLC plugin directory {directory}")
        names = {m.group(1) for p in directory.iterdir() if (m := PLUGIN.match(p.name))}
        if not names:
            raise SystemExit(f"No VLC plugin archives in {directory}")
        result[directory] = names
    return result


def check(directories: list[Path]) -> list[str]:
    problems = []
    for directory, names in plugin_names(directories).items():
        unused = sorted(n for n in names if FORBIDDEN.fullmatch(n))
        missing = sorted(REQUIRED - names)
        if unused:
            problems.append(f"{directory}: unused plugins still linked: {' '.join(unused)}")
        if missing:
            problems.append(f"{directory}: required plugins missing: {' '.join(missing)}")
    return problems


def feature_names() -> list[str]:
    return [flag.removeprefix("--disable-") for flag in DISABLED_FEATURES]


def rewrite(buildsystem: Path) -> list[str]:
    """Replace explicit --enable-<feature> of disabled features in libvlcjni's scripts.

    Returns the configure-related lines afterwards, for the build log."""
    scripts = sorted(buildsystem.glob("*.sh"))
    if not scripts:
        raise SystemExit(f"No libvlcjni build scripts in {buildsystem}")
    enable = re.compile(r"--enable-(" + "|".join(map(re.escape, feature_names())) + r")(?![\w-])")
    report = []
    for script in scripts:
        text = script.read_text(encoding="utf-8")
        updated, count = enable.subn(r"--disable-\1", text)
        if count:
            script.write_text(updated, encoding="utf-8")
            report.append(f"{script.name}: {count} explicit enable(s) turned into disable")
        for number, line in enumerate(updated.splitlines(), 1):
            if re.search(r"--(?:enable|disable)-[a-z]", line):
                report.append(f"{script.name}:{number}: {line.strip()}")
    return report


def main(argv: list[str]) -> int:
    if argv[1:] == ["flags"]:
        print(" ".join(DISABLED_FEATURES))
        return 0
    if len(argv) == 3 and argv[1] == "rewrite":
        for line in rewrite(Path(argv[2])):
            print(line)
        return 0
    if len(argv) >= 3 and argv[1] == "check":
        problems = check([Path(p) for p in argv[2:]])
        for problem in problems:
            print(problem, file=sys.stderr)
        if not problems:
            print(f"VLC plugin policy satisfied in {len(argv) - 2} build tree(s)")
        return 1 if problems else 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
