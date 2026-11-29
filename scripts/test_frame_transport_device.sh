#!/usr/bin/env bash
# Run only against the isolated .renderaudit installation, never a production app.
# Build and install matching application/test APKs before using this script.
set -euo pipefail
serial="${1:?Usage: bash scripts/test_frame_transport_device.sh SERIAL FIXTURE_DIRECTORY RESULTS_DIRECTORY}"
fixtures="${2:?Missing fixtures}"
results="${3:?Missing results directory}"
package=com.ambient.tv.renderaudit
runner="$package.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation"
mkdir -p "$results"
adb_() { adb -s "$serial" "$@"; }
adb_ get-state | grep -qx device
adb_ shell pm path "$package" | grep -q '^package:'
adb_ shell pm path "$package.test" | grep -q '^package:'
adb_ shell getprop > "$results/device-properties.txt"
run_case() {
    local name="$1" file="$2" hdr="$3" decoder="$4" transport="$5" expect="$6" scaler="$7" denoise="$8"
    local required_format="${9:-}" width="${10:-3840}" height="${11:-2160}" deint="${12:-}" cadence="${13:-}"
    local -a format_arg=() deint_arg=()
    if [[ -n "$deint" ]]; then
        deint_arg=(-e deinterlace on -e deinterlaceFilter "$deint" -e requiredGpuDeinterlace true -e requiredFilteredFps "$cadence")
    fi
    if [[ -n "$required_format" ]]; then format_arg=(-e requiredHwPixelFormat "$required_format"); fi
    local remote="/data/local/tmp/ambient-frame-transport-$name.mp4"
    [[ -s "$file" ]] || { echo "Missing required fixture: $file" >&2; return 2; }
    adb_ push "$file" "$remote" >/dev/null
    adb_ shell chmod 644 "$remote"
    adb_ shell am force-stop "$package"
    local rc=0
    adb_ shell am instrument -w -e matrix true -e backends mpv \
        -e clip "file:$remote" -e output vulkan -e decoder "$decoder" \
        -e frameTransport "$transport" -e hdr "$hdr" \
        -e requiredDecoder "$expect" -e requiredWidth "$width" -e requiredHeight "$height" \
        -e scaler "$scaler" -e denoise "$denoise" -e sampleMs 15000 "${format_arg[@]}" "${deint_arg[@]}" \
        -e strictSmoothness true "$runner" > "$results/$name.txt" 2>&1 || rc=$?
    adb_ shell dumpsys meminfo "$package" > "$results/$name.meminfo.txt" || true
    adb_ shell rm -f "$remote"
    if (( rc != 0 )) || ! grep -q 'RENDERER MATRIX CASE PASSED' "$results/$name.txt" ||
        grep -q 'FAIL:' "$results/$name.txt"; then
        echo "FAIL $name (see $results/$name.txt)" >&2; return 1
    fi
    echo "PASS $name"
}
# Fixtures: 2160p progressive motion clip, audio, at least 30 seconds; exact
# transfer/metadata verified independently. Strict resident tests intentionally
# fail on unsupported devices rather than reporting fallback as success.
run_case sdr-rgb "$fixtures/sdr24.mp4" SDR mediacodec resident mediacodec bilinear medium
run_case sdr-copy "$fixtures/sdr24.mp4" SDR mediacodec copy mediacodec-copy bilinear medium
run_case hdr10-rgb "$fixtures/hdr10.mp4" HDR10 mediacodec resident mediacodec bilinear off
run_case hlg-rgb "$fixtures/hlg.mp4" HLG mediacodec resident mediacodec bilinear off
# These require explicit native AHB formats and known chroma siting.
if [[ "${TEST_MEDIACODEC_PLANES:-0}" == 1 ]]; then
    for scaler in nnedi3_nns32 artcnn16 nis fsr; do
        run_case "sdr-planes-$scaler" "$fixtures/sdr24.mp4" SDR mediacodec resident mediacodec "$scaler" off nv12
    done
    run_case hdr10-planes "$fixtures/hdr10.mp4" HDR10 mediacodec resident mediacodec fsr off p010
    run_case hdr10plus-planes "$fixtures/hdr10plus.mp4" HDR10_PLUS mediacodec resident mediacodec bilinear off p010
fi
# 1080i50 woven frames, 25 pictures/s, known native chroma siting.
# A plane-sensitive shader forces the import before playback begins; the
# audit then demands native BWDIF and measures the actual output cadence.
if [[ "${TEST_MEDIACODEC_DEINTERLACE:-0}" == 1 ]]; then
    run_case mc-bwdif "$fixtures/interlaced1080i50.mp4" SDR mediacodec resident mediacodec nnedi3_nns32 off nv12 1920 1080 bwdif 25
    run_case mc-bwdif2x "$fixtures/interlaced1080i50.mp4" SDR mediacodec resident mediacodec nnedi3_nns32 off nv12 1920 1080 bwdif2x 50
fi
# Native Vulkan Video, not opaque MediaCodec RGB, retains YUV and metadata.
# Run on a device with support for the exact compressed profile.
if [[ "${TEST_NATIVE_VULKAN:-0}" == 1 ]]; then
    run_case hdr10plus-native "$fixtures/hdr10plus.mp4" HDR10_PLUS vulkan resident vulkan bilinear off
    run_case dovi-native "$fixtures/dovi.mp4" DOLBY_VISION vulkan resident vulkan bilinear off
fi
echo "Playback matrix passed. Physical HDR/display colour and power require separate measurement."
