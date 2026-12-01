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
# Require a single successful terminal result, not just a success message.
instrumentation_result_ok() {
    local log="$1"
    ! grep -Eq 'FAIL:|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=' "$log" &&
        awk '/^INSTRUMENTATION_CODE:/ {count++; if ($0 ~ /^INSTRUMENTATION_CODE: -1[[:space:]]*$/) ok++}
             END {exit !(count == 1 && ok == 1)}' "$log"
}
# Run the existing Media3 GPU fixtures as one strict, separately recorded suite.
# Unsupported capabilities are BLOCKED, never a successful qualification.
if [[ "${TEST_MEDIA3_SHADER_QUALIFICATION_ONLY:-0}" == 1 ]]; then
    shader_cases=(single-pass ssim anime4k fsrcnnx nnedi3 lut neural-compute)
    shader_summary="$results/media3-shader-qualification.tsv"
    shader_properties="$results/media3-shader-device-properties.txt"
    rm -f "$shader_summary" "$shader_properties"
    for name in "${shader_cases[@]}"; do
        rm -f "$results/media3-shader-$name.txt"
    done
    printf 'case\tstatus\n' > "$shader_summary"
    if [[ "${TEST_AHB_FIELD_QUALIFICATION_ONLY:-0}" == 1 ]]; then
        printf 'suite\tFAIL\n' >> "$shader_summary"
        echo 'Shader-only and AHB-field-only modes are mutually exclusive.' >&2
        exit 2
    fi
    shader_adb() { adb -s "$serial" "$@"; }
    if ! shader_adb get-state | grep -qx device ||
        ! shader_adb shell pm path "$package" | grep -q '^package:' ||
        ! shader_adb shell pm path "$package.test" | grep -q '^package:' ||
        ! shader_adb shell getprop > "$shader_properties"; then
        printf 'suite\tFAIL\n' >> "$shader_summary"
        echo 'Media3 shader qualification preflight failed.' >&2
        exit 1
    fi
    shader_failed=0
    shader_blocked=0
    run_shader_audit() {
        local name="$1" argument="$2" completion="$3"
        shift 3
        local log="$results/media3-shader-$name.txt" status=PASS rc=0 marker
        local -a extra=()
        case "$name" in
            nnedi3) extra=(-e nnediFull true);;
            neural-compute) extra=(-e computeFull true);;
        esac
        shader_adb shell am force-stop "$package" > "$log" 2>&1 || rc=$?
        if (( rc == 0 )); then
            shader_adb shell am instrument -w -e "$argument" true "${extra[@]}" "$runner" >> "$log" 2>&1 || rc=$?
        fi
        if (( rc != 0 )) || ! instrumentation_result_ok "$log" ||
            ! grep -Fq "$completion" "$log"; then
            status=FAIL
        elif grep -Fq 'SKIP ' "$log" ||
            { [[ "$name" == neural-compute ]] && grep -Fq 'PASS neural luma sampled RGBA parity: RGBA16F fallback' "$log"; }; then
            status=BLOCKED
        else
            for marker in "$@"; do
                if ! grep -Fq "$marker" "$log"; then
                    status=FAIL
                    break
                fi
            done
        fi
        printf '%s\t%s\n' "$name" "$status" >> "$shader_summary"
        echo "$status Media3 $name (see $log)"
        case "$status" in
            FAIL) shader_failed=$((shader_failed + 1));;
            BLOCKED) shader_blocked=$((shader_blocked + 1));;
        esac
    }
    run_shader_audit single-pass media3SinglePassShaders 'MEDIA3 SINGLE-PASS GPU AUDIT FINISHED' \
        'PASS GLES2 single-pass binder' 'PASS GLES3 single-pass binder' \
        'PASS GLES2 1 private LUTs' 'PASS GLES2 2 private LUTs' 'PASS GLES2 4 private LUTs' \
        'PASS GLES3 1 private LUTs' 'PASS GLES3 2 private LUTs' 'PASS GLES3 4 private LUTs' \
        'PASS GLES2 Deband neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES2 Deblock neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES2 Film Grain neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES2 Unsharp neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES2 CAS neutral gamma: 12 exact full-frame comparisons' \
        'PASS GLES2 RCAS neutral gamma: 12 exact full-frame comparisons' \
        'PASS GLES2 Denoise neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES3 Deband neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES3 Deblock neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES3 Film Grain neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES3 Unsharp neutral gamma: 36 exact full-frame comparisons' \
        'PASS GLES3 CAS neutral gamma: 12 exact full-frame comparisons' \
        'PASS GLES3 RCAS neutral gamma: 12 exact full-frame comparisons' \
        'PASS GLES3 Denoise neutral gamma: 36 exact full-frame comparisons'
    run_shader_audit ssim media3SsimShaders 'MEDIA3 SSIM GPU AUDIT FINISHED' \
        'PASS shared intermediate allocation, binding restoration and terminal release' \
        'PASS SSimDown compatible configure and terminal release lifecycle' \
        'PASS SSimSuper Cubic compatible configure and terminal release lifecycle' \
        'PASS SSimSuper Lanczos3 compatible configure and terminal release lifecycle' \
        'PASS SSimDown specialized resize: 24 exact full-frame comparisons' \
        'PASS SSimSuper Cubic specialized resize: 24 exact full-frame comparisons' \
        'PASS SSimSuper Lanczos3 specialized resize: 24 exact full-frame comparisons' \
        'PASS SSimSuper Cubic RG16F variance: 24 exact full-frame comparisons' \
        'PASS SSimSuper Lanczos3 RG16F variance: 24 exact full-frame comparisons'
    run_shader_audit anime4k media3Anime4kShaders 'MEDIA3 ANIME4K GPU AUDIT FINISHED' \
        'PASS anime4k 2x real GLES' 'PASS anime4k reconfigured real GLES' 'PASS anime4k restored 2x real GLES' 'PASS anime4k recreated 1.5x real GLES' \
        'PASS anime4k_denoise 2x real GLES' 'PASS anime4k_denoise reconfigured real GLES' 'PASS anime4k_denoise restored 2x real GLES' 'PASS anime4k_denoise recreated 1.5x real GLES' \
        'PASS anime4k_m 2x real GLES' 'PASS anime4k_m reconfigured real GLES' 'PASS anime4k_m restored 2x real GLES' 'PASS anime4k_m recreated 1.5x real GLES' \
        'PASS anime4k_denoise_m 2x real GLES' 'PASS anime4k_denoise_m reconfigured real GLES' 'PASS anime4k_denoise_m restored 2x real GLES' 'PASS anime4k_denoise_m recreated 1.5x real GLES'
    run_shader_audit fsrcnnx media3FsrcnnxShaders 'MEDIA3 FSRCNNX GPU AUDIT FINISHED' \
        'PASS FSRCNNX 8 real GLES shader' 'PASS FSRCNNX 16 real GLES shader' \
        'PASS fsrcnnx8 full-frame prediction format parity R16F' \
        'PASS fsrcnnx16 full-frame prediction format parity R16F' \
        'PASS fsrcnnx8 feature MRT parity: 17 to 31' \
        'PASS fsrcnnx8 feature MRT parity: 16 to 32' \
        'PASS fsrcnnx8 mapping MRT parity: 17 to 31' \
        'PASS fsrcnnx8 mapping MRT parity: 16 to 32' \
        'PASS fsrcnnx8 residual MRT parity: 17 to 31' \
        'PASS fsrcnnx8 residual MRT parity: 16 to 32' \
        'PASS fsrcnnx16 feature MRT parity: 17 to 31' \
        'PASS fsrcnnx16 feature MRT parity: 16 to 32' \
        'PASS fsrcnnx16 mapping MRT parity: 17 to 31' \
        'PASS fsrcnnx16 mapping MRT parity: 16 to 32' \
        'PASS fsrcnnx16 residual MRT parity: 17 to 31' \
        'PASS fsrcnnx16 residual MRT parity: 16 to 32' \
        'PASS Mitchell separable real GLES shader' 'PASS Mitchell downscale real GLES shader' \
        'PASS EWA Lanczos polar real GLES shader' 'PASS Oversample direct real GLES shader' \
        'PASS RAVU Lite active real GLES shader' 'PASS RAVU Lite direct real GLES shader' \
        'PASS graph binder 48 legacy-vs-retained/delta full-frame comparisons' \
        'PASS multipass framebuffer and viewport restoration'
    run_shader_audit nnedi3 media3Nnedi3Shaders 'MEDIA3 NNEDI3 GPU AUDIT FINISHED' \
        'PASS NNEDI3 16 real GLES shader' 'PASS NNEDI3 32 real GLES shader' \
        'PASS NNEDI3 64 real GLES shader' 'PASS NNEDI3 128 real GLES shader' \
        'PASS NNEDI3 256 real GLES shader' 'PASS NNEDI3 256 win8x6 real GLES shader' \
        'PASS nnedi3_nns16 full-frame intermediate format parity R16F x4' \
        'PASS nnedi3_nns32 full-frame intermediate format parity R16F x4' \
        'PASS nnedi3_nns64 full-frame intermediate format parity R16F x4' \
        'PASS nnedi3_nns128 full-frame intermediate format parity R16F x4' \
        'PASS nnedi3_nns256 full-frame intermediate format parity R16F x4' \
        'PASS nnedi3_nns256_win8x6 full-frame intermediate format parity R16F x4'
    run_shader_audit lut media3LutResources 'MEDIA3 LUT GPU AUDIT FINISHED' \
        'PASS LUT GL resources: 32 exact plane readbacks' \
        'PASS kernel anti-ringing: 432 exact RGBA8 output comparisons' \
        'PASS scaler targets: 24 exact viewport comparisons, 12 RAVU rebind comparisons; independent read framebuffer checked=true' \
        'PASS NIS packed LUT: 120 exact RGBA8 output comparisons' \
        'PASS ravu_lite_r2 luma R16F parity: 3 exact full-frame comparisons' \
        'PASS ravu_lite_r3 luma R16F parity: 3 exact full-frame comparisons' \
        'PASS ravu_lite_r4 luma R16F parity: 3 exact full-frame comparisons' \
        'PASS ewa_robidoux full-frame polar anti-ringing candidate parity' \
        'PASS ewa_robidouxsharp full-frame polar anti-ringing candidate parity' \
        'PASS small polar anti-ringing candidate: 72 exact RGBA8 output comparisons' \
        'PASS ewa_lanczos full-frame pruned polar support parity' \
        'PASS ewa_lanczossharp full-frame pruned polar support parity' \
        'PASS ewa_lanczossoft full-frame pruned polar support parity' \
        'PASS wide polar support: 162 exact RGBA8 output comparisons'
    run_shader_audit neural-compute media3NeuralComputeShaders 'MEDIA3 NEURAL COMPUTE GPU AUDIT FINISHED' \
        'PASS neural compute FP16 storage-only image binding' 'PASS neural luma sampled RGBA parity: R16F' \
        'PASS ArtCNN C4F16 real GLES shader' 'PASS CuNNy Veryfast SOFT real GLES shader' \
        'PASS artcnn32 real GLES shader' 'PASS artcnn16_ds real GLES shader' \
        'PASS artcnn16_dn real GLES shader' 'PASS artcnn32_ds real GLES shader' \
        'PASS artcnn32_dn real GLES shader' 'PASS cunny_fast_ds real GLES shader' \
        'PASS cunny_faster_ds real GLES shader' 'PASS cunny_fast_soft real GLES shader' \
        'PASS cunny_faster_soft real GLES shader' 'PASS cunny_fast_soft_q real GLES shader' \
        'PASS cunny_faster_soft_q real GLES shader' 'PASS cunny_veryfast_soft_q real GLES shader' \
        'PASS artcnn16 full-frame repeated configure/resize parity' \
        'PASS artcnn32 full-frame repeated configure/resize parity' \
        'PASS cunny_faster_soft_q full-frame repeated configure/resize parity' \
        'PASS artcnn16 terminal release and successor isolation' \
        'PASS artcnn32 terminal release and successor isolation' \
        'PASS cunny_faster_soft_q terminal release and successor isolation'
    shader_status=PASS
    if (( shader_failed > 0 )); then
        shader_status=FAIL
    elif (( shader_blocked > 0 )); then
        shader_status=BLOCKED
    fi
    printf 'suite\t%s\n' "$shader_status" >> "$shader_summary"
    echo "$shader_status Media3 shader audit suite ($shader_failed failed, $shader_blocked blocked)."
    # This gate measures correctness only, not sustained playback performance.
    [[ "$shader_status" == PASS ]]
    exit
fi
# Invalidate earlier evidence before touching the device: even a disconnected
# ADB session or missing audit APK must not leave a stale pass candidate.
if [[ "${TEST_AHB_FIELD_QUALIFICATION_ONLY:-0}" == 1 ]]; then
    codec="${AHB_QUAL_CODEC:?Set AHB_QUAL_CODEC to mpeg2video, h264 or hevc}"
    case "$codec" in mpeg2video|h264|hevc) ;; *) echo "Unsupported qualification codec" >&2; exit 2;; esac
    rm -f "$results/$codec.qualification-candidate.json" "$results/$codec.separate.qualification-candidate.json"
    # Old logs cannot be combined with a failed or incomplete new run.
    for parity in T B; do
        rm -f "$results/$codec-$parity.reference.txt" "$results/$codec-$parity.fixture.sha256"
        for rate in 25 50; do
            rm -f "$results/$codec-$parity-$rate.txt" "$results/$codec-$parity-$rate.native.txt" "$results/$codec-$parity-$rate.meminfo.txt"
        done
    done
fi
adb_() { adb -s "$serial" "$@"; }
adb_ get-state | grep -qx device
adb_ shell pm path "$package" | grep -q '^package:'
adb_ shell pm path "$package.test" | grep -q '^package:'
adb_ shell getprop > "$results/device-properties.txt"
old_level="$(adb_ shell getprop debug.ambienttv.mpv.log | tr -d '\r')"
restore_log_level() { adb_ shell setprop debug.ambienttv.mpv.log "$old_level" >/dev/null 2>&1 || true; }
trap restore_log_level EXIT
adb_ shell setprop debug.ambienttv.mpv.log info
renderer_matrix_passed() {
    local log="$1"
    [[ "$(grep -Ec 
}
run_case() {
    local name="$1" file="$2" hdr="$3" decoder="$4" transport="$5" expect="$6" scaler="$7" denoise="$8"
    local required_format="${9:-}" width="${10:-3840}" height="${11:-2160}" deint="${12:-}" cadence="${13:-}"
    local required_evidence="${14:-}" start_log="" required_pass="${15:-}"
    local -a format_arg=() deint_arg=() transport_arg=() pass_arg=()
    if [[ -n "$required_pass" ]]; then pass_arg=(-e requiredRenderPass "$required_pass"); fi
    local observed_transport=""
    if [[ "$expect" == mediacodec && "$transport" == resident ]]; then
        observed_transport=ahb-rgb
        if [[ "$required_format" == nv12 || "$required_format" == p010 ]]; then observed_transport=ahb-planes; fi
        transport_arg=(-e requiredTransport "$observed_transport")
    elif [[ "$expect" == vulkan ]]; then
        transport_arg=(-e requiredTransport vulkan)
    elif [[ "$expect" == *-copy ]]; then
        transport_arg=(-e requiredTransport copy)
    fi
    if [[ -n "$deint" ]]; then
        deint_arg=(-e deinterlace on -e deinterlaceFilter "$deint" -e requiredGpuDeinterlace true -e requiredFilteredFps "$cadence")
    fi
    if [[ -n "$required_format" ]]; then format_arg=(-e requiredHwPixelFormat "$required_format"); fi
    local remote="/data/local/tmp/ambient-frame-transport-$name.mp4"
    [[ -s "$file" ]] || { echo "Missing required fixture: $file" >&2; return 2; }
    adb_ push "$file" "$remote" >/dev/null
    adb_ shell chmod 644 "$remote"
    adb_ shell am force-stop "$package"
    if [[ -n "$required_evidence" || "$observed_transport" == ahb-* ]]; then
        start_log="$(adb_ shell date '+%m-%d %H:%M:%S.000' | tr -d '\r')"
    fi
    local rc=0
    adb_ shell am instrument -w -e matrix true -e backends mpv \
        -e clip "file:$remote" -e output vulkan -e decoder "$decoder" \
        -e frameTransport "$transport" -e hdr "$hdr" \
        -e requiredDecoder "$expect" -e requiredWidth "$width" -e requiredHeight "$height" \
        -e scaler "$scaler" -e denoise "$denoise" -e sampleMs 15000 "${format_arg[@]}" "${deint_arg[@]}" "${transport_arg[@]}" "${pass_arg[@]}" \
        -e strictSmoothness true "$runner" > "$results/$name.txt" 2>&1 || rc=$?
    adb_ shell dumpsys meminfo "$package" > "$results/$name.meminfo.txt" || true
    if [[ -n "$start_log" ]]; then
        adb_ logcat -d -T "$start_log" -s AmbientMPV:I > "$results/$name.native.txt"
        if [[ -n "$required_evidence" ]] && ! grep -Fq "$required_evidence" "$results/$name.native.txt"; then
            echo "Missing native evidence: $required_evidence" >&2; rc=1
        fi
        if [[ "$observed_transport" == ahb-* ]]; then
            local pattern='rgba(8|16f)'
            if [[ "$observed_transport" == ahb-planes ]]; then pattern="$required_format"; fi
            local import_height="$height"
            if [[ "$required_evidence" == "Ambient AHB separate field weave verified" ]]; then import_height=$((height/2)); fi
            if ! grep -Eq "Ambient AHB GPU import submitted: $pattern ${width}x${import_height}" "$results/$name.native.txt"; then
                echo "Missing native GPU import evidence for $name" >&2; rc=1
            fi
        fi
    fi
    adb_ shell rm -f "$remote"
    if (( rc != 0 )) || ! renderer_matrix_passed "$results/$name.txt"; then
        echo "FAIL $name (see $results/$name.txt)" >&2; return 1
    fi
    echo "PASS $name"
}
# Isolated qualification matrix. Do not silently skip an unavailable codec:
# absence of a fixture or any failed check means no qualification candidate.
if [[ "${TEST_AHB_FIELD_QUALIFICATION_ONLY:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    codec="${AHB_QUAL_CODEC:?Set AHB_QUAL_CODEC to mpeg2video, h264 or hevc}"
    case "$codec" in mpeg2video|h264|hevc) ;; *) echo "Unsupported qualification codec" >&2; exit 2;; esac
    # Previous candidates and evidence were invalidated before ADB access.
    mode="${AHB_QUAL_MODE:-woven}"
    case "$mode" in woven) cache=ahb-field-reference.txt; evidence="Ambient AHB woven field verified";; separate) cache=ahb-field-half-reference.txt; evidence="Ambient AHB separate field weave verified";; *) exit 2;; esac
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt cache/ahb-field-half-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    cleanup_fields
    adb_ shell setprop debug.ambienttv.mpv.log info
    for parity in T B; do
        fixture="$fixtures/$codec-$parity.mp4"
        [[ "$mode" != separate ]] || fixture="$fixtures/$codec-separate-$parity.mp4"
        manifest="$results/$codec-$parity.reference.txt"
        python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
        read -r tag width height count < "$manifest"
        [[ "$tag" == ambient-ahb-fields-v1 && "$count" -ge 375 ]]
        # Reject progressive/mixed-field fixtures mislabeled by file name.
        awk -v p="$parity" 'NR>1 && $2!=p {exit 1}' "$manifest"
        actual_codec="$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of default=nw=1:nk=1 "$fixture")"
        [[ "$actual_codec" == "$codec" ]]
        for rate in 25 50; do
            name="$codec-$parity-$rate"
            filter=bwdif
            [[ "$rate" != 50 ]] || filter=bwdif2x
            adb_ shell am force-stop "$package"
            adb_ shell run-as "$package" mkdir -p cache
            adb_ shell -T "run-as $package sh -c 'cat > cache/$cache'" < "$manifest"
            run_case "$name" "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 "$width" "$height" "$filter" "$rate" "$evidence"
        done
        sha256sum "$fixture" > "$results/$codec-$parity.fixture.sha256"
    done
    python3 "$root/scripts/verify_ahb_field_qualification.py" "$results" "$codec" --mode "$mode"
    echo "$mode reference matrix collected; manual lifecycle review still required."
    exit 0
fi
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
# Optional real upscaling cases: use a 4K output with a 1080p source, not a
# native-size 4K source. Assert actual render-pass descriptions, not selection.
if [[ "${TEST_SHADER_PASSES:-0}" == 1 ]]; then
    run_case shader-artcnn "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec artcnn16 off nv12 1920 1080 "" "" "" "ArtCNN"
    run_case shader-fsr "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec fsr off nv12 1920 1080 "" "" "" "FidelityFX"
fi
# Native Vulkan Video BWDIF only; MediaCodec field layout remains unproven.
if [[ "${TEST_NATIVE_VULKAN_DEINTERLACE:-0}" == 1 ]]; then
    run_case vk-bwdif "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif 25
    run_case vk-bwdif2x "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif2x 50
fi
# Exact raw-plane audit: the manifest is generated by a separate software
# decode. Only the isolated renderaudit app reads this private cache file.
# Actual SHA-256 comparison requires a diagnostic GPU readback per frame.
if [[ "${TEST_MEDIACODEC_AHB_FIELDS:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    fixture="$fixtures/interlaced1080i50.mp4"
    manifest="$results/ahb-field-reference.txt"
    python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    adb_ shell am force-stop "$package"
    adb_ shell run-as "$package" mkdir -p cache
    adb_ shell -T "run-as $package sh -c 'cat > cache/ahb-field-reference.txt'" < "$manifest"
    run_case ahb-bwdif "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif 25 "Ambient AHB woven field verified"
    run_case ahb-bwdif2x "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif2x 50 "Ambient AHB woven field verified"
    cleanup_fields
    trap restore_log_level EXIT
fi
# Strict physical Dolby tests: real authored P7 FEL and P10 AV1 clips.
# The additional native log evidence differentiates a genuine EL acquire
# and RPU mapping from a merely successful base-layer decoder.
if [[ "${TEST_MEDIACODEC_DOVI:-0}" == 1 ]]; then
    run_case dovi-fel-ahb "$fixtures/dovi-p7-fel.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    run_case dovi-av1-p10-ahb "$fixtures/dovi-p10-av1.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient P10 raw AV1 RPU mapped"
fi
if [[ "${TEST_MEDIACODEC_DOVI_SPLIT:-0}" == 1 ]]; then
    # Independently authored two-track P7 fixture with RPU only on the EL.
    run_case dovi-fel-split "$fixtures/dovi-p7-fel-split.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    grep -Fq "Ambient FEL separate-track RPU transferred" "$results/dovi-fel-split.native.txt"
fi
# Native Vulkan Video, not opaque MediaCodec RGB, retains YUV and metadata.
# Run on a device with support for the exact compressed profile.
if [[ "${TEST_NATIVE_VULKAN:-0}" == 1 ]]; then
    run_case hdr10plus-native "$fixtures/hdr10plus.mp4" HDR10_PLUS vulkan resident vulkan bilinear off
    run_case dovi-native "$fixtures/dovi.mp4" DOLBY_VISION vulkan resident vulkan bilinear off
fi
echo "Playback matrix passed. Physical HDR/display colour and power require separate measurement."
^(INSTRUMENTATION_RESULT: stream=)?RENDERER MATRIX CASE PASSED[ \t]*\r?
}
run_case() {
    local name="$1" file="$2" hdr="$3" decoder="$4" transport="$5" expect="$6" scaler="$7" denoise="$8"
    local required_format="${9:-}" width="${10:-3840}" height="${11:-2160}" deint="${12:-}" cadence="${13:-}"
    local required_evidence="${14:-}" start_log="" required_pass="${15:-}"
    local -a format_arg=() deint_arg=() transport_arg=() pass_arg=()
    if [[ -n "$required_pass" ]]; then pass_arg=(-e requiredRenderPass "$required_pass"); fi
    local observed_transport=""
    if [[ "$expect" == mediacodec && "$transport" == resident ]]; then
        observed_transport=ahb-rgb
        if [[ "$required_format" == nv12 || "$required_format" == p010 ]]; then observed_transport=ahb-planes; fi
        transport_arg=(-e requiredTransport "$observed_transport")
    elif [[ "$expect" == vulkan ]]; then
        transport_arg=(-e requiredTransport vulkan)
    elif [[ "$expect" == *-copy ]]; then
        transport_arg=(-e requiredTransport copy)
    fi
    if [[ -n "$deint" ]]; then
        deint_arg=(-e deinterlace on -e deinterlaceFilter "$deint" -e requiredGpuDeinterlace true -e requiredFilteredFps "$cadence")
    fi
    if [[ -n "$required_format" ]]; then format_arg=(-e requiredHwPixelFormat "$required_format"); fi
    local remote="/data/local/tmp/ambient-frame-transport-$name.mp4"
    [[ -s "$file" ]] || { echo "Missing required fixture: $file" >&2; return 2; }
    adb_ push "$file" "$remote" >/dev/null
    adb_ shell chmod 644 "$remote"
    adb_ shell am force-stop "$package"
    if [[ -n "$required_evidence" || "$observed_transport" == ahb-* ]]; then
        start_log="$(adb_ shell date '+%m-%d %H:%M:%S.000' | tr -d '\r')"
    fi
    local rc=0
    adb_ shell am instrument -w -e matrix true -e backends mpv \
        -e clip "file:$remote" -e output vulkan -e decoder "$decoder" \
        -e frameTransport "$transport" -e hdr "$hdr" \
        -e requiredDecoder "$expect" -e requiredWidth "$width" -e requiredHeight "$height" \
        -e scaler "$scaler" -e denoise "$denoise" -e sampleMs 15000 "${format_arg[@]}" "${deint_arg[@]}" "${transport_arg[@]}" "${pass_arg[@]}" \
        -e strictSmoothness true "$runner" > "$results/$name.txt" 2>&1 || rc=$?
    adb_ shell dumpsys meminfo "$package" > "$results/$name.meminfo.txt" || true
    if [[ -n "$start_log" ]]; then
        adb_ logcat -d -T "$start_log" -s AmbientMPV:I > "$results/$name.native.txt"
        if [[ -n "$required_evidence" ]] && ! grep -Fq "$required_evidence" "$results/$name.native.txt"; then
            echo "Missing native evidence: $required_evidence" >&2; rc=1
        fi
        if [[ "$observed_transport" == ahb-* ]]; then
            local pattern='rgba(8|16f)'
            if [[ "$observed_transport" == ahb-planes ]]; then pattern="$required_format"; fi
            local import_height="$height"
            if [[ "$required_evidence" == "Ambient AHB separate field weave verified" ]]; then import_height=$((height/2)); fi
            if ! grep -Eq "Ambient AHB GPU import submitted: $pattern ${width}x${import_height}" "$results/$name.native.txt"; then
                echo "Missing native GPU import evidence for $name" >&2; rc=1
            fi
        fi
    fi
    adb_ shell rm -f "$remote"
    if (( rc != 0 )) || ! renderer_matrix_passed "$results/$name.txt"; then
        echo "FAIL $name (see $results/$name.txt)" >&2; return 1
    fi
    echo "PASS $name"
}
# Isolated qualification matrix. Do not silently skip an unavailable codec:
# absence of a fixture or any failed check means no qualification candidate.
if [[ "${TEST_AHB_FIELD_QUALIFICATION_ONLY:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    codec="${AHB_QUAL_CODEC:?Set AHB_QUAL_CODEC to mpeg2video, h264 or hevc}"
    case "$codec" in mpeg2video|h264|hevc) ;; *) echo "Unsupported qualification codec" >&2; exit 2;; esac
    # Previous candidates and evidence were invalidated before ADB access.
    mode="${AHB_QUAL_MODE:-woven}"
    case "$mode" in woven) cache=ahb-field-reference.txt; evidence="Ambient AHB woven field verified";; separate) cache=ahb-field-half-reference.txt; evidence="Ambient AHB separate field weave verified";; *) exit 2;; esac
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt cache/ahb-field-half-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    cleanup_fields
    adb_ shell setprop debug.ambienttv.mpv.log info
    for parity in T B; do
        fixture="$fixtures/$codec-$parity.mp4"
        [[ "$mode" != separate ]] || fixture="$fixtures/$codec-separate-$parity.mp4"
        manifest="$results/$codec-$parity.reference.txt"
        python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
        read -r tag width height count < "$manifest"
        [[ "$tag" == ambient-ahb-fields-v1 && "$count" -ge 375 ]]
        # Reject progressive/mixed-field fixtures mislabeled by file name.
        awk -v p="$parity" 'NR>1 && $2!=p {exit 1}' "$manifest"
        actual_codec="$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of default=nw=1:nk=1 "$fixture")"
        [[ "$actual_codec" == "$codec" ]]
        for rate in 25 50; do
            name="$codec-$parity-$rate"
            filter=bwdif
            [[ "$rate" != 50 ]] || filter=bwdif2x
            adb_ shell am force-stop "$package"
            adb_ shell run-as "$package" mkdir -p cache
            adb_ shell -T "run-as $package sh -c 'cat > cache/$cache'" < "$manifest"
            run_case "$name" "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 "$width" "$height" "$filter" "$rate" "$evidence"
        done
        sha256sum "$fixture" > "$results/$codec-$parity.fixture.sha256"
    done
    python3 "$root/scripts/verify_ahb_field_qualification.py" "$results" "$codec" --mode "$mode"
    echo "$mode reference matrix collected; manual lifecycle review still required."
    exit 0
fi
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
# Optional real upscaling cases: use a 4K output with a 1080p source, not a
# native-size 4K source. Assert actual render-pass descriptions, not selection.
if [[ "${TEST_SHADER_PASSES:-0}" == 1 ]]; then
    run_case shader-artcnn "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec artcnn16 off nv12 1920 1080 "" "" "" "ArtCNN"
    run_case shader-fsr "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec fsr off nv12 1920 1080 "" "" "" "FidelityFX"
fi
# Native Vulkan Video BWDIF only; MediaCodec field layout remains unproven.
if [[ "${TEST_NATIVE_VULKAN_DEINTERLACE:-0}" == 1 ]]; then
    run_case vk-bwdif "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif 25
    run_case vk-bwdif2x "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif2x 50
fi
# Exact raw-plane audit: the manifest is generated by a separate software
# decode. Only the isolated renderaudit app reads this private cache file.
# Actual SHA-256 comparison requires a diagnostic GPU readback per frame.
if [[ "${TEST_MEDIACODEC_AHB_FIELDS:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    fixture="$fixtures/interlaced1080i50.mp4"
    manifest="$results/ahb-field-reference.txt"
    python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    adb_ shell am force-stop "$package"
    adb_ shell run-as "$package" mkdir -p cache
    adb_ shell -T "run-as $package sh -c 'cat > cache/ahb-field-reference.txt'" < "$manifest"
    run_case ahb-bwdif "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif 25 "Ambient AHB woven field verified"
    run_case ahb-bwdif2x "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif2x 50 "Ambient AHB woven field verified"
    cleanup_fields
    trap restore_log_level EXIT
fi
# Strict physical Dolby tests: real authored P7 FEL and P10 AV1 clips.
# The additional native log evidence differentiates a genuine EL acquire
# and RPU mapping from a merely successful base-layer decoder.
if [[ "${TEST_MEDIACODEC_DOVI:-0}" == 1 ]]; then
    run_case dovi-fel-ahb "$fixtures/dovi-p7-fel.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    run_case dovi-av1-p10-ahb "$fixtures/dovi-p10-av1.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient P10 raw AV1 RPU mapped"
fi
if [[ "${TEST_MEDIACODEC_DOVI_SPLIT:-0}" == 1 ]]; then
    # Independently authored two-track P7 fixture with RPU only on the EL.
    run_case dovi-fel-split "$fixtures/dovi-p7-fel-split.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    grep -Fq "Ambient FEL separate-track RPU transferred" "$results/dovi-fel-split.native.txt"
fi
# Native Vulkan Video, not opaque MediaCodec RGB, retains YUV and metadata.
# Run on a device with support for the exact compressed profile.
if [[ "${TEST_NATIVE_VULKAN:-0}" == 1 ]]; then
    run_case hdr10plus-native "$fixtures/hdr10plus.mp4" HDR10_PLUS vulkan resident vulkan bilinear off
    run_case dovi-native "$fixtures/dovi.mp4" DOLBY_VISION vulkan resident vulkan bilinear off
fi
echo "Playback matrix passed. Physical HDR/display colour and power require separate measurement."
 "$log")" == 1 ]] &&
        instrumentation_result_ok "$log"
}
run_case() {
    local name="$1" file="$2" hdr="$3" decoder="$4" transport="$5" expect="$6" scaler="$7" denoise="$8"
    local required_format="${9:-}" width="${10:-3840}" height="${11:-2160}" deint="${12:-}" cadence="${13:-}"
    local required_evidence="${14:-}" start_log="" required_pass="${15:-}"
    local -a format_arg=() deint_arg=() transport_arg=() pass_arg=()
    if [[ -n "$required_pass" ]]; then pass_arg=(-e requiredRenderPass "$required_pass"); fi
    local observed_transport=""
    if [[ "$expect" == mediacodec && "$transport" == resident ]]; then
        observed_transport=ahb-rgb
        if [[ "$required_format" == nv12 || "$required_format" == p010 ]]; then observed_transport=ahb-planes; fi
        transport_arg=(-e requiredTransport "$observed_transport")
    elif [[ "$expect" == vulkan ]]; then
        transport_arg=(-e requiredTransport vulkan)
    elif [[ "$expect" == *-copy ]]; then
        transport_arg=(-e requiredTransport copy)
    fi
    if [[ -n "$deint" ]]; then
        deint_arg=(-e deinterlace on -e deinterlaceFilter "$deint" -e requiredGpuDeinterlace true -e requiredFilteredFps "$cadence")
    fi
    if [[ -n "$required_format" ]]; then format_arg=(-e requiredHwPixelFormat "$required_format"); fi
    local remote="/data/local/tmp/ambient-frame-transport-$name.mp4"
    [[ -s "$file" ]] || { echo "Missing required fixture: $file" >&2; return 2; }
    adb_ push "$file" "$remote" >/dev/null
    adb_ shell chmod 644 "$remote"
    adb_ shell am force-stop "$package"
    if [[ -n "$required_evidence" || "$observed_transport" == ahb-* ]]; then
        start_log="$(adb_ shell date '+%m-%d %H:%M:%S.000' | tr -d '\r')"
    fi
    local rc=0
    adb_ shell am instrument -w -e matrix true -e backends mpv \
        -e clip "file:$remote" -e output vulkan -e decoder "$decoder" \
        -e frameTransport "$transport" -e hdr "$hdr" \
        -e requiredDecoder "$expect" -e requiredWidth "$width" -e requiredHeight "$height" \
        -e scaler "$scaler" -e denoise "$denoise" -e sampleMs 15000 "${format_arg[@]}" "${deint_arg[@]}" "${transport_arg[@]}" "${pass_arg[@]}" \
        -e strictSmoothness true "$runner" > "$results/$name.txt" 2>&1 || rc=$?
    adb_ shell dumpsys meminfo "$package" > "$results/$name.meminfo.txt" || true
    if [[ -n "$start_log" ]]; then
        adb_ logcat -d -T "$start_log" -s AmbientMPV:I > "$results/$name.native.txt"
        if [[ -n "$required_evidence" ]] && ! grep -Fq "$required_evidence" "$results/$name.native.txt"; then
            echo "Missing native evidence: $required_evidence" >&2; rc=1
        fi
        if [[ "$observed_transport" == ahb-* ]]; then
            local pattern='rgba(8|16f)'
            if [[ "$observed_transport" == ahb-planes ]]; then pattern="$required_format"; fi
            local import_height="$height"
            if [[ "$required_evidence" == "Ambient AHB separate field weave verified" ]]; then import_height=$((height/2)); fi
            if ! grep -Eq "Ambient AHB GPU import submitted: $pattern ${width}x${import_height}" "$results/$name.native.txt"; then
                echo "Missing native GPU import evidence for $name" >&2; rc=1
            fi
        fi
    fi
    adb_ shell rm -f "$remote"
    if (( rc != 0 )) || ! renderer_matrix_passed "$results/$name.txt"; then
        echo "FAIL $name (see $results/$name.txt)" >&2; return 1
    fi
    echo "PASS $name"
}
# Isolated qualification matrix. Do not silently skip an unavailable codec:
# absence of a fixture or any failed check means no qualification candidate.
if [[ "${TEST_AHB_FIELD_QUALIFICATION_ONLY:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    codec="${AHB_QUAL_CODEC:?Set AHB_QUAL_CODEC to mpeg2video, h264 or hevc}"
    case "$codec" in mpeg2video|h264|hevc) ;; *) echo "Unsupported qualification codec" >&2; exit 2;; esac
    # Previous candidates and evidence were invalidated before ADB access.
    mode="${AHB_QUAL_MODE:-woven}"
    case "$mode" in woven) cache=ahb-field-reference.txt; evidence="Ambient AHB woven field verified";; separate) cache=ahb-field-half-reference.txt; evidence="Ambient AHB separate field weave verified";; *) exit 2;; esac
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt cache/ahb-field-half-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    cleanup_fields
    adb_ shell setprop debug.ambienttv.mpv.log info
    for parity in T B; do
        fixture="$fixtures/$codec-$parity.mp4"
        [[ "$mode" != separate ]] || fixture="$fixtures/$codec-separate-$parity.mp4"
        manifest="$results/$codec-$parity.reference.txt"
        python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
        read -r tag width height count < "$manifest"
        [[ "$tag" == ambient-ahb-fields-v1 && "$count" -ge 375 ]]
        # Reject progressive/mixed-field fixtures mislabeled by file name.
        awk -v p="$parity" 'NR>1 && $2!=p {exit 1}' "$manifest"
        actual_codec="$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of default=nw=1:nk=1 "$fixture")"
        [[ "$actual_codec" == "$codec" ]]
        for rate in 25 50; do
            name="$codec-$parity-$rate"
            filter=bwdif
            [[ "$rate" != 50 ]] || filter=bwdif2x
            adb_ shell am force-stop "$package"
            adb_ shell run-as "$package" mkdir -p cache
            adb_ shell -T "run-as $package sh -c 'cat > cache/$cache'" < "$manifest"
            run_case "$name" "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 "$width" "$height" "$filter" "$rate" "$evidence"
        done
        sha256sum "$fixture" > "$results/$codec-$parity.fixture.sha256"
    done
    python3 "$root/scripts/verify_ahb_field_qualification.py" "$results" "$codec" --mode "$mode"
    echo "$mode reference matrix collected; manual lifecycle review still required."
    exit 0
fi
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
# Optional real upscaling cases: use a 4K output with a 1080p source, not a
# native-size 4K source. Assert actual render-pass descriptions, not selection.
if [[ "${TEST_SHADER_PASSES:-0}" == 1 ]]; then
    run_case shader-artcnn "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec artcnn16 off nv12 1920 1080 "" "" "" "ArtCNN"
    run_case shader-fsr "$fixtures/sdr1080p.mp4" SDR mediacodec resident mediacodec fsr off nv12 1920 1080 "" "" "" "FidelityFX"
fi
# Native Vulkan Video BWDIF only; MediaCodec field layout remains unproven.
if [[ "${TEST_NATIVE_VULKAN_DEINTERLACE:-0}" == 1 ]]; then
    run_case vk-bwdif "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif 25
    run_case vk-bwdif2x "$fixtures/interlaced1080i50.mp4" SDR vulkan resident vulkan bilinear off "" 1920 1080 bwdif2x 50
fi
# Exact raw-plane audit: the manifest is generated by a separate software
# decode. Only the isolated renderaudit app reads this private cache file.
# Actual SHA-256 comparison requires a diagnostic GPU readback per frame.
if [[ "${TEST_MEDIACODEC_AHB_FIELDS:-0}" == 1 ]]; then
    root="$(cd "$(dirname "$0")/.." && pwd)"
    fixture="$fixtures/interlaced1080i50.mp4"
    manifest="$results/ahb-field-reference.txt"
    python3 "$root/scripts/prepare_ahb_field_reference.py" "$fixture" "$manifest"
    cleanup_fields() {
        adb_ shell am force-stop "$package" >/dev/null 2>&1 || true
        adb_ shell run-as "$package" rm -f cache/ahb-field-reference.txt >/dev/null 2>&1 || true
        restore_log_level
    }
    trap cleanup_fields EXIT
    adb_ shell am force-stop "$package"
    adb_ shell run-as "$package" mkdir -p cache
    adb_ shell -T "run-as $package sh -c 'cat > cache/ahb-field-reference.txt'" < "$manifest"
    run_case ahb-bwdif "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif 25 "Ambient AHB woven field verified"
    run_case ahb-bwdif2x "$fixture" SDR mediacodec resident mediacodec bilinear off nv12 1920 1080 bwdif2x 50 "Ambient AHB woven field verified"
    cleanup_fields
    trap restore_log_level EXIT
fi
# Strict physical Dolby tests: real authored P7 FEL and P10 AV1 clips.
# The additional native log evidence differentiates a genuine EL acquire
# and RPU mapping from a merely successful base-layer decoder.
if [[ "${TEST_MEDIACODEC_DOVI:-0}" == 1 ]]; then
    run_case dovi-fel-ahb "$fixtures/dovi-p7-fel.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    run_case dovi-av1-p10-ahb "$fixtures/dovi-p10-av1.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient P10 raw AV1 RPU mapped"
fi
if [[ "${TEST_MEDIACODEC_DOVI_SPLIT:-0}" == 1 ]]; then
    # Independently authored two-track P7 fixture with RPU only on the EL.
    run_case dovi-fel-split "$fixtures/dovi-p7-fel-split.mp4" DOLBY_VISION mediacodec resident mediacodec bilinear off p010 3840 2160 "" "" "Ambient FEL dual-resident BL/EL acquired"
    grep -Fq "Ambient FEL separate-track RPU transferred" "$results/dovi-fel-split.native.txt"
fi
# Native Vulkan Video, not opaque MediaCodec RGB, retains YUV and metadata.
# Run on a device with support for the exact compressed profile.
if [[ "${TEST_NATIVE_VULKAN:-0}" == 1 ]]; then
    run_case hdr10plus-native "$fixtures/hdr10plus.mp4" HDR10_PLUS vulkan resident vulkan bilinear off
    run_case dovi-native "$fixtures/dovi.mp4" DOLBY_VISION vulkan resident vulkan bilinear off
fi
echo "Playback matrix passed. Physical HDR/display colour and power require separate measurement."
