#!/usr/bin/env python3
"""Minimal reproducible extension of pinned Monogram MTProto: channels.leaveChannel.

The source is GPL-3.0-only. Original upstream ref and exact modifications are
retained for corresponding-source distribution. Fails closed on changed upstream
API/ABI and is idempotent for local repeated builds.

Written to survive upstream releases: new functions are appended instead of anchored,
upstream items are found by name, and the few edits inside upstream functions ignore
formatting. Edits marked optional() are speed-only and are skipped with a warning when
they no longer fit. Every other mismatch is collected and reported in one run.
./build.sh libs-update runs this script against a new release before moving the pin.

Every upstream file this script changes gets a dated modification notice at its
top (GPL-3.0 section 5a). Files it removes are listed in docs/monogram-integration.md.
"""
import contextlib
from pathlib import Path
import re
import sys

root = Path(sys.argv[1]).resolve()
changes = {}

# GPL-3.0 section 5a: modified files carry a prominent notice with a relevant date.
# The date is fixed (not the build date) so repeated builds stay reproducible.
MODIFICATION_DATE = "2026-12-23"
NOTICE_MARKER = "Modified by Ambient TV, "
COMMENT_PREFIX = {".rs": "//", ".kt": "//", ".kts": "//", ".toml": "#"}
MODIFICATIONS = {
    "settings.gradle.kts":
        "restrict Gradle to the MTProto module and use the provisioned JDK",
    "build.gradle.kts":
        "remove unused application, Compose, serialization, KSP and Google Services plugin resolution",
    "vendor/mono-rs/crates/mono-proto-client/src/lanes.rs":
        "prefer warm same-DC media lanes and promote queued foreground requests",
    "vendor/mono-rs/crates/mono-proto-runtime/src/transfer_policy.rs":
        "honor live promotion during download admission",
    "vendor/mono-rs/crates/mono-proto-client/src/media_lane.rs":
        "avoid duplicate decoding and lane splitting for captured ranges",
    "native/mtproto/build.gradle.kts":
        "isolated opt-in ARM64 CPU flags to Android cargo-ndk tasks",
    "vendor/mono-rs/crates/mono-proto-messages/src/membership.rs":
        "added leave_chat (Telegram channels.leaveChannel)",
    "vendor/mono-rs/crates/mono-proto-client/src/membership.rs":
        "added leave_chat client call",
    "vendor/mono-rs/crates/mono-proto-client/src/dispatch.rs":
        "added leave_chat and search_global_channels dispatch",
    "native/mtproto-rs/src/ffi.rs":
        "added leave_chat, search_global_filtered and bounded in-memory media ranges and complete previews; removed unused exports; unexported UniFFI functions and callback interfaces Ambient TV does not call",
    "vendor/mono-rs/crates/mono-proto-media/src/download.rs":
        "added scoped bounded in-memory range and exact-size preview output with existing session publication",
    "vendor/mono-rs/crates/mono-proto-media/src/profile.rs":
        "bounded preview and playing request windows independently of full file downloads",
    "vendor/mono-rs/crates/mono-proto-media/src/thumbs.rs":
        "select smallest adequate network preview from indexed Telegram sizes for Ambient cards",
    "vendor/mono-rs/crates/mono-proto-media/src/index.rs":
        "retain bounded network preview dimensions during Telegram media indexing",
    "vendor/mono-rs/crates/mono-proto-media/src/location.rs":
        "resolve scoped card size without changing full photo or video downloads",
    "vendor/mono-rs/crates/mono-proto-client/src/media_download.rs":
        "kept unknown-size and small full downloads on a single request window",
    "native/mtproto-rs/src/lib.rs":
        "removed sticker, VPX, waveform and QR modules",
    "native/mtproto-rs/Cargo.toml":
        "removed rxing (QR) and tlottie (sticker) dependencies",
    "vendor/mono-rs/crates/mono-proto-messages/src/messages/search_rpc.rs":
        "added search_global_channels (messages.searchGlobal with media filter, channels only)",
    "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeLoader.kt":
        "use the verified absolute UniFFI library override for platform-verifier JNI",
    "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNative.kt":
        "added leaveChat; removed members that name DTOs without UniFFI declaration",
    "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeStub.kt":
        "removed members that name DTOs without UniFFI declaration",
    "native/mtproto-rs/src/dto.rs":
        "dropped UniFFI declarations of DTOs that no function exported to Ambient TV reaches",
    "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeUniFfi.kt":
        "added leaveChat binding; methods needing unexported UniFFI functions throw UnsupportedOperationException; removed members that name DTOs without UniFFI declaration",
}


def modification_notice(relative: str) -> str:
    what = MODIFICATIONS.get(relative)
    if what is None and re.fullmatch(r"native/mtproto-rs/src/\w+\.rs", relative):
        what = "unexported UniFFI functions Ambient TV does not call"
    prefix = COMMENT_PREFIX.get(Path(relative).suffix)
    if what is None or prefix is None:
        raise SystemExit(f"No modification notice defined for {relative}")
    return (f"{prefix} {NOTICE_MARKER}{MODIFICATION_DATE}: {what}.\n"
            f"{prefix} Changed by scripts/patch_monogram_leave.py; distributed under GPL-3.0-only.\n")


class Mismatch(Exception):
    """An upstream source no longer has the shape an edit expects."""


mismatches = []
optional_edits = None


@contextlib.contextmanager
def optional(what: str):
    """Speed-only edits: apply all of them or, when one no longer fits, none."""
    global optional_edits
    before, optional_edits = dict(changes), what
    try:
        yield
    except Mismatch as error:
        changes.clear()
        changes.update(before)
        print(f"WARNING: skipped optional Monogram optimization ({what}): {error}", file=sys.stderr)
    finally:
        optional_edits = None


def mismatch(relative: str, problem: str, text: str = "") -> None:
    first = next((line.strip() for line in text.splitlines() if line.strip()), "")
    message = f"{relative}: {problem}" + (f": {first}" if first else "")
    if optional_edits:
        raise Mismatch(message)
    mismatches.append(message)


def stop_on_mismatch() -> None:
    if mismatches:
        raise SystemExit("Unexpected pinned Monogram API, nothing was changed:\n  " + "\n  ".join(mismatches))


def load(relative: str) -> str:
    path = root / relative
    if path in changes:
        return changes[path]
    if not path.is_file():
        mismatch(relative, "file is gone")
        return ""
    return path.read_text(encoding="utf-8")


def find(source: str, wanted: str) -> list:
    """Spans of wanted in source; falls back to a match that ignores formatting.

    Upstream runs rustfmt between releases, which moves line breaks and trailing commas."""
    exact = [(m.start(), m.end()) for m in re.finditer(re.escape(wanted), source)]
    if exact:
        return exact
    tokens = re.findall(r"\w+|[^\w\s]", wanted)
    pattern = ""
    for index, token in enumerate(tokens):
        if index:
            words = re.match(r"\w", token) and re.match(r"\w", tokens[index - 1])
            pattern += r"\s+" if words else r"\s*"
            if token in ")]}" and tokens[index - 1] != ",":
                pattern += r",?\s*"
        pattern += re.escape(token)
    lead = re.match(r"\s*", wanted).group(0).rsplit("\n", 1)[-1]
    return [(m.start(), m.end()) for m in re.finditer(r"[ \t]*" * bool(lead) + pattern, source)]


def amend(relative: str, before: str, after: str) -> None:
    source = load(relative)
    if after in source:
        changes[root / relative] = source
        return
    spans = find(source, before)
    if len(spans) != 1:
        mismatch(relative, f"expected unique anchor, found {len(spans)}", before)
        return
    start, end = spans[0]
    if before.endswith("\n") and not source[start:end].endswith("\n"):
        end += len(re.match(r"[ \t]*\n?", source[end:]).group(0))
    changes[root / relative] = source[:start] + after + source[end:]


def append(relative: str, addition: str, marker: str) -> None:
    """Add free-standing items at the end of a file; needs no upstream anchor."""
    source = load(relative)
    if source and marker not in source:
        source = source.rstrip("\n") + "\n\n" + addition.strip("\n") + "\n"
    changes[root / relative] = source


def insert_after(relative: str, opening: str, addition: str, marker: str) -> None:
    """Add members right after the line matching the regex opening (a class header)."""
    source = load(relative)
    if marker not in source:
        found = list(re.finditer(opening, source))
        if len(found) != 1:
            mismatch(relative, f"expected one match for {opening!r}, found {len(found)}")
            return
        source = source[:found[0].end()] + addition + "\n" + source[found[0].end():]
    changes[root / relative] = source


def rust_block_end(source: str, start: int) -> int:
    """End index after the brace block that opens at or after start (balanced braces only)."""
    first = source.index("{", start)
    depth = 0
    for i in range(first, len(source)):
        if source[i] == "{":
            depth += 1
        elif source[i] == "}":
            depth -= 1
            if depth == 0:
                return i + 1
    raise SystemExit("Unbalanced Rust declaration in pinned Monogram")


messages = "vendor/mono-rs/crates/mono-proto-messages/src/membership.rs"
append(messages, """/// Telegram channels.leaveChannel, preserving the updated peer/dialog metadata.
pub fn leave_chat(state: &mut MembershipContext<'_>, chat_id: i64) -> Result<(), MtprotoError> {
    if channel_id_from_chat_id(chat_id).is_none() {
        return Err(MtprotoError::Message("leave is only supported for channels".into()));
    }
    let cached = peers::require_usable_peer(&state.peers, chat_id)?;
    let response: Updates = crate::api_invoke::invoke_api(
        &mut state.snapshot,
        state.api_id,
        mono_proto::latest::api::ChannelsLeaveChannelRequest {
            channel: Box::new(InputChannel::InputChannel(InputChannelConstructor {
                channel_id: cached.id,
                access_hash: cached.access_hash,
            })),
        },
    )?;
    let (users, chats) = updates_users_chats(&response);
    cache_from_users_chats(
        &mut state.peers, &mut state.media, users.into_iter(), chats.iter().cloned(),
    );
    Ok(())
}
""",
           "pub fn leave_chat(state: &mut MembershipContext")
client = "vendor/mono-rs/crates/mono-proto-client/src/membership.rs"
append(client, """pub fn leave_chat(state: &mut ClientState, chat_id: i64) -> Result<(), MtprotoError> {
    mono_proto_messages::membership::leave_chat(&mut context(state), chat_id)
}
""",
           "pub fn leave_chat(state: &mut ClientState")
dispatch = "vendor/mono-rs/crates/mono-proto-client/src/dispatch.rs"
append(dispatch, """pub fn leave_chat(handle: u64, chat_id: i64) -> Result<(), MtprotoError> {
    with_client_mut(handle, |state| {
        call_with_migrate(state, |state| super::membership::leave_chat(state, chat_id))
    })
}
""",
           "pub fn leave_chat(handle: u64")
ffi = "native/mtproto-rs/src/ffi.rs"
append(ffi, """#[uniffi::export]
pub fn leave_chat(handle: u64, chat_id: i64) -> Result<(), MtprotoError> {
    mono_proto_client::dispatch::leave_chat(handle, chat_id)
}
""",
           "pub fn leave_chat(handle: u64")
api = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNative.kt"
insert_after(api, r"(?m)^interface MtprotoNative\b[^{\n]*\{\n",
             """    /** Telegram channels.leaveChannel. Available in the Ambient TV opt-in patched build. */
    @Throws(MtprotoException::class)
    fun leaveChat(handle: Long, chatId: Long): Unit =
        throw MtprotoException.Message("leave channel requires native patch")
""",
             "fun leaveChat(handle: Long, chatId: Long)")
adapter = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeUniFfi.kt"
insert_after(adapter, r"(?m)^(?:internal |public )?(?:class|object) MtprotoNativeUniFfi\b[^{]*\{\n",
             """    override fun leaveChat(handle: Long, chatId: Long) {
        uniffi.monogram_mtproto.leaveChat(handle.toULong(), chatId)
    }
""",
             "override fun leaveChat(handle: Long, chatId: Long)")

# Category timelines: one messages.searchGlobal with a media filter over all channels
# instead of one messages.search per channel (FLOOD_WAIT on a first load without cache).
# Upstream (since 0.5.0) has search_global_filtered with a folder but no broadcasts-only
# scope; Ambient adds search_global_channels on top of upstream's request builder.
search_rpc = "vendor/mono-rs/crates/mono-proto-messages/src/messages/search_rpc.rs"
append(search_rpc, """/// Ambient TV: messages.searchGlobal with a media filter, optionally only channels.
#[allow(clippy::too_many_arguments)]
pub fn search_global_channels(
    snapshot: &mut Snapshot,
    api_id: i32,
    peers: &mut HashMap<i64, CachedPeer>,
    media: &mut MediaIndex,
    query: &str,
    filter: &str,
    broadcasts_only: bool,
    offset_rate: i32,
    offset_peer_id: i64,
    offset_id: i32,
    limit: i32,
) -> Result<GlobalMessageSearchDto, MtprotoError> {
    let mut request = global_search_request(
        peers, query, filter, offset_rate, offset_peer_id, offset_id, limit, 0,
    )?;
    if broadcasts_only {
        request.flags |= MessagesSearchGlobalRequest::BROADCASTS_ONLY_FLAG;
        request.broadcasts_only = Some(Box::new(mono_proto::latest::api::True::True(
            mono_proto::latest::api::TrueConstructor {},
        )));
    }
    let response: mono_proto::latest::api::MessagesMessages =
        api_invoke::invoke_api(snapshot, api_id, request)?;
    let (messages, next_rate, _) = dialogs::dtos_from_messages_page(response, peers, media)?;
    let (next_rate, next_peer_id, next_offset_id) = next_global_page(&messages, next_rate);
    Ok(GlobalMessageSearchDto {
        messages,
        next_rate,
        next_peer_id,
        next_offset_id,
    })
}
""",
           "pub fn search_global_channels(")
append(dispatch, """#[allow(clippy::too_many_arguments)]
pub fn search_global_channels(
    handle: u64,
    query: String,
    filter: String,
    broadcasts_only: bool,
    offset_rate: i32,
    offset_peer_id: i64,
    offset_id: i32,
    limit: i32,
) -> Result<crate::GlobalMessageSearchDto, MtprotoError> {
    with_client_mut(handle, |state| {
        call_with_migrate(state, |state| {
            crate::message_ops::search_rpc::search_global_channels(
                &mut state.snapshot,
                state.api_id,
                &mut state.peers,
                &mut state.media,
                &query,
                &filter,
                broadcasts_only,
                offset_rate,
                offset_peer_id,
                offset_id,
                limit,
            )
        })
    })
}
""",
           "pub fn search_global_channels(")
append(ffi, """#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn search_global_filtered(
    handle: u64,
    query: String,
    filter: String,
    broadcasts_only: bool,
    offset_rate: i32,
    offset_peer_id: i64,
    offset_id: i32,
    limit: i32,
) -> Result<GlobalMessageSearchDto, MtprotoError> {
    mono_proto_client::dispatch::search_global_channels(
        handle, query, filter, broadcasts_only, offset_rate, offset_peer_id, offset_id, limit,
    )
}
""",
           "pub fn search_global_filtered(")

# Ambient TV needs Telegram account/media transport, not Monogram sticker animation,
# VPX or H.264 picker decoding, waveform generation, or its separate Rust QR codec.
# Ambient's QR renderer is already used for account setup. Remove these transitive
# Rust dependencies *before* compiling while retaining the pinned UniFFI media API.
# This is intentionally a source patch: Cargo's LTO cannot remove exported FFI.
UNUSED_RUST_MODULES = ("lottie", "picker_video", "qr", "vpx", "waveform")
UNUSED_CRATES = ("flate2", "openh264", "rxing", "tlottie")
UNUSED_MODULE_TYPES = ("LottieSize", "VpxAlphaFrame", "VpxFrame")

crate = "native/mtproto-rs/Cargo.toml"
source = load(crate)
for name in UNUSED_CRATES:
    source = re.sub(rf"(?m)^{name} = .*\n", "", source)
if re.search(rf"(?m)^(?!#).*\b(?:{'|'.join(UNUSED_CRATES)})\b", source):
    mismatch(crate, "unused codec dependency has an unknown form")
changes[root / crate] = source

unused = "|".join(UNUSED_RUST_MODULES)
lib = "native/mtproto-rs/src/lib.rs"
source = re.sub(rf"(?m)^(?:#\[[^\n]*\]\n)*(?:pub(?:\(crate\))? )?mod (?:{unused});\n", "", load(lib))
source = re.sub(rf"(?m)^pub use (?:{unused})::[^;]*;\n", "", source)
if re.search(rf"\b(?:mod|use) (?:{unused})\b", source):
    mismatch(lib, "unused module has an unknown form")
changes[root / lib] = source

source = re.sub(rf"(?m)^use crate::(?:{unused});\n", "", load(ffi))
exported_function = re.compile(r"(?m)^(?:///[^\n]*\n)*#\[uniffi::export\]\n(?:#\[[^\n]*\]\n)*pub fn \w+\(")
for match in reversed(list(exported_function.finditer(source))):
    end = rust_block_end(source, match.end())
    if re.search(rf"\b(?:{unused})::", source[match.start():end]):
        source = source[:match.start()] + source[end:].lstrip("\n")
for name in UNUSED_MODULE_TYPES:
    source = re.sub(rf"\b{name},\s*", "", source)
if re.search(rf"\b(?:{unused})::|\b(?:{'|'.join(UNUSED_MODULE_TYPES)})\b", source):
    mismatch(ffi, "unused codec function has an unknown form")
changes[root / ffi] = source

# The upstream Kotlin facades reference native functions removed above.
# They are not used by Ambient TV; exclude them from the compiled AAR.
unused_wrappers = {
    "native/mtproto/src/main/java/org/monogram/mtproto/LottieNative.kt": "object LottieNative",
    "native/mtproto/src/main/java/org/monogram/mtproto/PickerH264.kt": "object PickerH264",
    "native/mtproto/src/main/java/org/monogram/mtproto/VpxNative.kt": "object VpxNative",
}
for relative, expected in unused_wrappers.items():
    wrapper = root / relative
    if wrapper.exists() and expected not in wrapper.read_text(encoding="utf-8"):
        mismatch(relative, "unexpected Kotlin facade")


# Native performance patch: the original range RPC, reference refresh, DC migration,
# CDN fallback and session-lease checks remain authoritative. Only the bounded
# origin range's output sink changes; file downloads keep their original path.
range_output = "vendor/mono-rs/crates/mono-proto-media/src/download.rs"
append(range_output, """// Scoped to a single synchronous range RPC and its exact private destination.
struct AmbientRangeCapture {
    destination: std::path::PathBuf,
    staged: Option<(std::path::PathBuf, Vec<u8>)>,
    published: bool,
    limit: u64,
}
std::thread_local! {
    static AMBIENT_RANGE: std::cell::RefCell<Option<AmbientRangeCapture>> =
        const { std::cell::RefCell::new(None) };
}
/// Validate both final JVM part lengths before either array can be published.
pub fn ambient_validate_part_lengths(total: usize, first: usize, second: usize) -> Result<(), MtprotoError> {
    let part = AMBIENT_RANGE_LIMIT as usize;
    if first != part || !(1..=part).contains(&second) || total != first + second {
        return Err(MtprotoError::Message("incomplete or invalid media window".into()));
    }
    Ok(())
}
pub fn ambient_capture_range<T>(
    destination: &std::path::Path,
    work: impl FnOnce() -> Result<T, MtprotoError>,
) -> Result<(T, Option<Vec<u8>>), MtprotoError> {
    ambient_capture_range_bounded(destination, AMBIENT_RANGE_LIMIT, work)
}
pub fn ambient_capture_range_bounded<T>(
    destination: &std::path::Path,
    limit: u64,
    work: impl FnOnce() -> Result<T, MtprotoError>,
) -> Result<(T, Option<Vec<u8>>), MtprotoError> {
    if limit != AMBIENT_RANGE_LIMIT && limit != 2 * AMBIENT_RANGE_LIMIT {
        return Err(MtprotoError::Message("invalid media range capacity".into()));
    }
    AMBIENT_RANGE.with(|slot| {
        let mut slot = slot.borrow_mut();
        if slot.is_some() {
            return Err(MtprotoError::Message("nested media range capture".into()));
        }
        *slot = Some(AmbientRangeCapture {
            destination: destination.to_owned(), staged: None, published: false, limit,
        });
        Ok(())
    })?;
    struct Reset;
    impl Drop for Reset {
        fn drop(&mut self) { AMBIENT_RANGE.with(|slot| { slot.borrow_mut().take(); }); }
    }
    let _reset = Reset;
    let result = work()?;
    let payload = AMBIENT_RANGE.with(|slot| {
        slot.borrow_mut().take().and_then(|capture| {
            if capture.published { capture.staged.map(|(_, bytes)| bytes) } else { None }
        })
    });
    Ok((result, payload))
}
// The complete-preview mode is deliberately distinct from playback ranges.
std::thread_local! {
    static AMBIENT_PREVIEW_SIZE: std::cell::Cell<Option<u64>> = const { std::cell::Cell::new(None) };
    static AMBIENT_PREVIEW_EOF: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}
pub fn ambient_prepare_preview(size: Option<i64>, inline: bool) -> Result<(), MtprotoError> {
    AMBIENT_PREVIEW_SIZE.with(|slot| {
        if slot.get().is_none() { return Ok(()); }
        // Display MediaRef intentionally has file_size=None upstream. Do not invent
        // a size from the full video/document. Unknown sizes require explicit EOF.
        if inline || size.is_some_and(|size| size > (2 * AMBIENT_RANGE_LIMIT) as i64) {
            return Err(MtprotoError::Message("ambient preview requires file sink".into()));
        }
        slot.set(Some(size.filter(|size| *size > 0).unwrap_or(0) as u64));
        Ok(())
    })
}
pub fn ambient_complete_preview_active() -> bool {
    AMBIENT_PREVIEW_SIZE.with(|slot| slot.get().is_some())
}
fn ambient_note_preview_eof() {
    AMBIENT_PREVIEW_EOF.with(|slot| slot.set(true));
}
pub fn ambient_capture_complete_preview<T>(
    destination: &std::path::Path,
    work: impl FnOnce() -> Result<T, MtprotoError>,
) -> Result<Vec<u8>, MtprotoError> {
    AMBIENT_PREVIEW_SIZE.with(|slot| {
        if slot.get().is_some() {
            return Err(MtprotoError::Message("nested preview capture".into()));
        }
        slot.set(Some(0));
        AMBIENT_PREVIEW_EOF.with(|eof| eof.set(false));
        Ok(())
    })?;
    struct Reset;
    impl Drop for Reset {
        fn drop(&mut self) {
            AMBIENT_PREVIEW_SIZE.with(|slot| slot.set(None));
            AMBIENT_PREVIEW_EOF.with(|slot| slot.set(false));
        }
    }
    let _reset = Reset;
    let (_, payload) = ambient_capture_range_bounded(destination, 2 * AMBIENT_RANGE_LIMIT, work)?;
    let expected = AMBIENT_PREVIEW_SIZE.with(|slot| slot.get().unwrap_or(0));
    let bytes = payload.ok_or_else(|| MtprotoError::Message("ambient preview requires file sink".into()))?;
    let eof = AMBIENT_PREVIEW_EOF.with(|slot| slot.get());
    if bytes.is_empty() || (expected != 0 && bytes.len() as u64 != expected) ||
        (expected == 0 && !eof) {
        return Err(MtprotoError::Message("incomplete captured preview".into()));
    }
    Ok(bytes)
}
static AMBIENT_CDN_RANGES: std::sync::atomic::AtomicBool =
    std::sync::atomic::AtomicBool::new(false);
pub fn set_ambient_cdn_ranges(enabled: bool) {
    AMBIENT_CDN_RANGES.store(enabled, std::sync::atomic::Ordering::Relaxed);
}
fn ambient_cdn_ranges() -> bool {
    AMBIENT_CDN_RANGES.load(std::sync::atomic::Ordering::Relaxed)
}
pub fn ambient_range_capacity(destination: &std::path::Path) -> u64 {
    AMBIENT_RANGE.with(|slot| slot.borrow().as_ref()
        .filter(|capture| capture.destination.as_path() == destination)
        .map_or(AMBIENT_RANGE_LIMIT, |capture| capture.limit))
}
pub fn ambient_capture_active(destination: &std::path::Path) -> bool {
    AMBIENT_RANGE.with(|slot| slot.borrow().as_ref().is_some_and(|capture| capture.destination.as_path() == destination))
}
fn ambient_range_cancelled(destination: &std::path::Path) -> bool {
    if ambient_capture_active(destination) && mono_proto_runtime::request_control::current_id() != 0 {
        mono_proto_runtime::request_control::check().is_err()
    } else {
        download_cancelled(destination)
    }
}
fn ambient_begin_range(destination: &std::path::Path) -> bool {
    AMBIENT_RANGE.with(|slot| {
        let mut slot = slot.borrow_mut();
        if let Some(capture) = slot.as_mut().filter(|c| c.destination.as_path() == destination) {
            capture.staged = None;
            capture.published = false;
            AMBIENT_PREVIEW_EOF.with(|slot| slot.set(false));
            true
        } else { false }
    })
}
pub fn ambient_stage_range(destination: &std::path::Path, stage: &std::path::Path, bytes: Vec<u8>) {
    AMBIENT_RANGE.with(|slot| {
        if let Some(capture) = slot.borrow_mut().as_mut().filter(|c| c.destination.as_path() == destination) {
            capture.staged = Some((stage.to_owned(), bytes));
        }
    });
}
// Called only within the existing publish_media session/connection/request guards.
fn ambient_publish_range(destination: &std::path::Path, stage: &std::path::Path) -> bool {
    AMBIENT_RANGE.with(|slot| {
        let mut slot = slot.borrow_mut();
        if let Some(capture) = slot.as_mut().filter(|c| c.destination.as_path() == destination)
            && capture.staged.as_ref().is_some_and(|(path, _)| path.as_path() == stage) {
            capture.published = true;
            return true;
        }
        false
    })
}
pub const AMBIENT_RANGE_LIMIT: u64 = 512 * 1024;
enum AmbientRangeOutput {
    File(std::fs::File),
    Memory(std::io::Cursor<Vec<u8>>, u64),
}
impl AmbientRangeOutput {
    fn set_len(&mut self, len: u64) -> std::io::Result<()> {
        match self {
            Self::File(file) => file.set_len(len),
            Self::Memory(cursor, limit) if len <= *limit => {
                cursor.get_mut().resize(len as usize, 0);
                Ok(())
            }
            Self::Memory(..) => Err(std::io::Error::other("oversized captured media range")),
        }
    }
}
impl std::io::Seek for AmbientRangeOutput {
    fn seek(&mut self, pos: std::io::SeekFrom) -> std::io::Result<u64> {
        match self {
            Self::File(file) => std::io::Seek::seek(file, pos),
            Self::Memory(cursor, _) => std::io::Seek::seek(cursor, pos),
        }
    }
}
impl std::io::Write for AmbientRangeOutput {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        match self {
            Self::File(file) => std::io::Write::write(file, bytes),
            Self::Memory(cursor, limit) => {
                if cursor.position().checked_add(bytes.len() as u64)
                    .is_none_or(|end| end > *limit) {
                    return Err(std::io::Error::other("oversized captured media range"));
                }
                std::io::Write::write(cursor, bytes)
            }
        }
    }
    fn flush(&mut self) -> std::io::Result<()> {
        match self {
            Self::File(file) => std::io::Write::flush(file),
            Self::Memory(..) => Ok(()),
        }
    }
}
#[cfg(test)]
mod ambient_range_tests {
    use super::*;
    #[test]
    fn two_part_capture_keeps_single_part_default_and_enforces_bound() {
        use std::io::Write;
        let dest = std::path::Path::new("ambient-window");
        assert_eq!(ambient_range_capacity(dest), AMBIENT_RANGE_LIMIT);
        let (_, payload) = ambient_capture_range_bounded(dest, 2 * AMBIENT_RANGE_LIMIT, || {
            assert_eq!(ambient_range_capacity(dest), 2 * AMBIENT_RANGE_LIMIT);
            assert!(ambient_begin_range(dest));
            let mut out = AmbientRangeOutput::Memory(std::io::Cursor::new(Vec::new()), ambient_range_capacity(dest));
            out.write_all(&[1; AMBIENT_RANGE_LIMIT as usize]).unwrap();
            out.write_all(&[2; AMBIENT_RANGE_LIMIT as usize]).unwrap();
            assert!(out.write_all(&[3]).is_err());
            let AmbientRangeOutput::Memory(cursor, _) = out else { panic!("memory sink"); };
            ambient_stage_range(dest, dest, cursor.into_inner());
            assert!(ambient_publish_range(dest, dest));
            Ok(())
        }).unwrap();
        let bytes = payload.unwrap();
        assert_eq!(bytes.len(), 2 * AMBIENT_RANGE_LIMIT as usize);
        assert!(bytes[..AMBIENT_RANGE_LIMIT as usize].iter().all(|b| *b == 1));
        assert!(bytes[AMBIENT_RANGE_LIMIT as usize..].iter().all(|b| *b == 2));
        assert_eq!(ambient_range_capacity(dest), AMBIENT_RANGE_LIMIT);
    }
    #[test]
    fn jni_two_array_window_requires_exact_lengths_including_short_tail() {
        let part = AMBIENT_RANGE_LIMIT as usize;
        assert!(ambient_validate_part_lengths(2 * part, part, part).is_ok());
        assert!(ambient_validate_part_lengths(part + 17, part, 17).is_ok());
        assert!(ambient_validate_part_lengths(part + 16, part, 17).is_err());
        assert!(ambient_validate_part_lengths(part + 18, part, 17).is_err());
        assert!(ambient_validate_part_lengths(part, part, 0).is_err());
        assert!(ambient_validate_part_lengths(2 * part, part - 1, part + 1).is_err());
    }
    #[test]
    fn only_published_exact_destination_and_stage_are_returned() {
        let dest = std::path::Path::new("ambient-range");
        let stage = std::path::Path::new("ambient-stage");
        let (_, payload) = ambient_capture_range(dest, || {
            assert!(ambient_begin_range(dest));
            ambient_stage_range(dest, stage, vec![1, 2, 3]);
            assert!(!ambient_publish_range(dest, std::path::Path::new("other-stage")));
            assert!(ambient_publish_range(dest, stage));
            Ok(())
        }).unwrap();
        assert_eq!(payload, Some(vec![1, 2, 3]));
        let (_, payload) = ambient_capture_range(dest, || {
            assert!(ambient_begin_range(dest));
            ambient_stage_range(dest, stage, vec![1]);
            assert!(ambient_begin_range(dest)); // retry invalidates old staging
            Ok(())
        }).unwrap();
        assert!(payload.is_none());
        assert!(!ambient_begin_range(dest));
    }
    #[test]
    fn real_range_sink_collects_reduced_wire_parts_without_payload_file() {
        use mono_proto::latest::api::{StorageFileType, StorageFileUnknownConstructor, UploadFileConstructor};
        let root = std::env::temp_dir().join(format!("ambient-range-{}-{:?}", std::process::id(), std::thread::current().id()));
        std::fs::create_dir_all(&root).unwrap();
        let dest = root.join("chunk");
        // Deserialized so that new optional upstream fields need no change here.
        let location = MediaLocation::Document {
            id: 987654321, access_hash: 4, file_reference: vec![1],
            thumb_size: String::new(), dc_id: 2, mime_type: "video/mp4".into(),
        };
        let media: MediaRef = serde_json::from_value(serde_json::json!({
            "file_size": 2 * i64::from(FAST_CHUNK), "kind": "video",
            "cache_key": "ambient-range", "location": location,
        })).unwrap();
        let _window = bind_download_profile(DownloadProfile::Playing);
        set_forced_chunk(FAST_CHUNK);
        let mut offsets = Vec::new();
        let (_, payload) = ambient_capture_range(&dest, || {
            let staged = StagedDownload::new(&dest)?;
            download_media_range_batched_streaming_capped(
                2, &media, staged.path(), &dest, Some(0), 1, None,
                |_, requests, _| {
                    assert_eq!(requests.len(), 1);
                    let request = &requests[0];
                    assert!(request.cdn_supported.is_none());
                    if request.limit == FAST_CHUNK {
                        return Err(MtprotoError::Message("LIMIT_INVALID".into()));
                    }
                    assert_eq!(request.limit, DEFAULT_CHUNK);
                    offsets.push(request.offset);
                    Ok(vec![Ok(UploadFile::UploadFile(UploadFileConstructor {
                        type_: Box::new(StorageFileType::StorageFileUnknown(StorageFileUnknownConstructor {})),
                        mtime: 0, bytes: vec![9; DEFAULT_CHUNK as usize],
                    }))])
                },
            )?;
            assert!(!staged.path().exists());
            staged.publish(&dest)
        }).unwrap();
        assert_eq!(offsets, (0..4).map(|i| i64::from(i * DEFAULT_CHUNK)).collect::<Vec<_>>());
        assert_eq!(payload.unwrap(), vec![9; FAST_CHUNK as usize]);
        assert!(!dest.exists());
        std::fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn complete_preview_rejects_unknown_size_and_truncated_payload() {
        let dest = std::path::Path::new("ambient-preview-test");
        assert!(ambient_capture_complete_preview(dest, || {
            ambient_prepare_preview(None, false)?;
            ambient_stage_range(dest, dest, vec![1, 2, 3]);
            assert!(ambient_publish_range(dest, dest));
            Ok(())
        }).is_err());
        let unknown = ambient_capture_complete_preview(dest, || {
            ambient_prepare_preview(None, false)?;
            ambient_note_preview_eof();
            ambient_stage_range(dest, dest, vec![1, 2, 3]);
            assert!(ambient_publish_range(dest, dest));
            Ok(())
        }).unwrap();
        assert_eq!(unknown, vec![1, 2, 3]);
        assert!(ambient_capture_complete_preview(dest, || {
            ambient_prepare_preview(Some(4), false)?;
            ambient_stage_range(dest, dest, vec![1, 2, 3]);
            assert!(ambient_publish_range(dest, dest));
            Ok(())
        }).is_err());
        let bytes = ambient_capture_complete_preview(dest, || {
            ambient_prepare_preview(Some(4), false)?;
            ambient_stage_range(dest, dest, vec![1, 2, 3, 4]);
            assert!(ambient_publish_range(dest, dest));
            Ok(())
        }).unwrap();
        assert_eq!(bytes, vec![1, 2, 3, 4]);
    }
    #[test]
    fn captured_output_is_bounded() {
        use std::io::{Seek, SeekFrom, Write};
        let mut out = AmbientRangeOutput::Memory(std::io::Cursor::new(Vec::new()), AMBIENT_RANGE_LIMIT);
        out.seek(SeekFrom::Start(AMBIENT_RANGE_LIMIT - 1)).unwrap();
        assert!(out.write_all(&[1, 2]).is_err());
        assert!(out.set_len(AMBIENT_RANGE_LIMIT + 1).is_err());
    }
}
""", "struct AmbientRangeCapture")
amend(range_output,
      "        remove_staging_sidecars(&self.path);\n        fs::rename(&self.path, destination)",
      """        if ambient_publish_range(destination, &self.path) {
            // No staging file was created: preserve avoids cleanup syscalls.
            self.preserve = true;
            return Ok(destination.display().to_string());
        }
        remove_staging_sidecars(&self.path);
        fs::rename(&self.path, destination)""")
# Reserve a unique logical stage path without opening a file for RAM ranges.
# Inline and exceptional paths can still create the stage and publish it normally.
amend(range_output,
      """            let path = PathBuf::from(name);
            match fs::OpenOptions::new()""",
      """            let path = PathBuf::from(name);
            if !resume && ambient_capture_active(destination) {
                return Ok(Self { path, preserve: false, _lock: lock });
            }
            match fs::OpenOptions::new()""")
amend(range_output,
      """        let lock = DestinationLock::acquire(destination);
        if let Some(parent) = destination""",
      """        let lock = DestinationLock::acquire(destination);
        if !ambient_capture_active(destination)
            && let Some(parent) = destination""")
amend(range_output,
      """    let location = input_location(&media.location)?;
    if let Some(parent) = dest_path.parent() {""",
      """    let location = input_location(&media.location)?;
    if !ambient_capture_active(cancellation_path)
        && let Some(parent) = dest_path.parent() {""")
amend(range_output,
      """        let mut file_len = fs::metadata(dest_path)
            .map(|meta| meta.len() as i64)
            .unwrap_or(0);""",
      """        let mut file_len = if stream { 0 } else {
            fs::metadata(dest_path).map(|meta| meta.len() as i64).unwrap_or(0)
        };""")
amend(range_output,
      "        let mut out = if !stream && file_len > 0 {",
      """        let ambient_range = stream && ambient_begin_range(cancellation_path);
        let capture_limit = ambient_range_capacity(cancellation_path);
        let mut out = if ambient_range {
            AmbientRangeOutput::Memory(std::io::Cursor::new(Vec::new()), capture_limit)
        } else if !stream && file_len > 0 {""")
amend(range_output,
      """            file
        } else {
            fs::File::create(dest_path).map_err(|e| MtprotoError::Message(e.to_string()))?
        };
        let window""",
      """            AmbientRangeOutput::File(file)
        } else {
            AmbientRangeOutput::File(fs::File::create(dest_path).map_err(|e| MtprotoError::Message(e.to_string()))?)
        };
        let window""")
amend(range_output,
      """        out.flush()
            .map_err(|e| MtprotoError::Message(e.to_string()))?;
        Ok(())
    })();""",
      """        out.flush()
            .map_err(|e| MtprotoError::Message(e.to_string()))?;
        if let AmbientRangeOutput::Memory(cursor, _) = out {
            ambient_stage_range(cancellation_path, dest_path, cursor.into_inner());
        }
        Ok(())
    })();""")
# Kotlin asks for a 512 KiB aligned range; LIMIT_INVALID may reduce the wire part
# to 128 KiB. Keep collecting until the requested range is full or EOF is proven.
amend(range_output,
      """                    .min((FAST_CHUNK / chunk).max(1) as usize)""",
      """                    .min(((origin.saturating_add(if ambient_range { capture_limit as i64 } else { i64::from(FAST_CHUNK) }) - next)
                        .max(1) / i64::from(chunk)).max(1) as usize)
                    .min(if ambient_complete_preview_active() { 1 } else { usize::MAX })""")
amend(range_output,
      """                if stream {
                    break 'download;
                }
                if last_part {""",
      """                if stream {
                    if ambient_range && ambient_complete_preview_active() {
                        // One wire request at a time: an actual short/empty getFile
                        // response proves EOF. Reject holes and a full unknown-size cap.
                        if downloaded_bytes != written_end - origin {
                            return Err(MtprotoError::Message("incomplete captured preview".into()));
                        }
                        if last_part { ambient_note_preview_eof(); }
                        if written_end >= origin.saturating_add(capture_limit as i64)
                            && !last_part && media.file_size.is_none_or(|size| size <= 0) {
                            return Err(MtprotoError::Message("ambient preview requires file sink".into()));
                        }
                    }
                    if !ambient_range || last_part || written_end >= origin.saturating_add(capture_limit as i64)
                        || media.file_size.is_some_and(|size| size > 0 && written_end >= size) {
                        break 'download;
                    }
                    if written_end <= next {
                        return Err(MtprotoError::Message("incomplete media range".into()));
                    }
                    next = written_end;
                    continue 'download;
                }
                if last_part {""")
amend(range_output,
      "                    let seek = offset.unwrap_or(next);",
      "                    let seek = if ambient_range { next } else { offset.unwrap_or(next) };")
amend(range_output,
      "                let (flags, cdn_supported) = cdn_fields_for_seek(origin);",
      """                // CDN's whole-file receiver is inappropriate for a bounded range.
                let (flags, cdn_supported) = if ambient_range {
                    if ambient_cdn_ranges() && !ambient_complete_preview_active() {
                        crate::media_cdn::getfile_cdn_fields()
                    } else { (0, None) }
                } else { cdn_fields_for_seek(origin) };""")
# Keep small and unknown-size transfers at one wire request (old latency fix).
profile_source = "vendor/mono-rs/crates/mono-proto-media/src/profile.rs"
append(profile_source, """// Opt in from Ambient TV; keep upstream default profile behavior unchanged.
static AMBIENT_MEDIA_MODE: std::sync::atomic::AtomicBool =
    std::sync::atomic::AtomicBool::new(false);
pub fn set_ambient_media_mode(enabled: bool) {
    AMBIENT_MEDIA_MODE.store(enabled, std::sync::atomic::Ordering::Relaxed);
}
pub fn ambient_media_mode() -> bool {
    AMBIENT_MEDIA_MODE.load(std::sync::atomic::Ordering::Relaxed)
}
""", "static AMBIENT_MEDIA_MODE:")
amend(profile_source,
      "        in_flight: maximum.in_flight.min(policy.pipeline_parts()),",
      """        in_flight: if ambient_media_mode() && profile != DownloadProfile::User {
            1
        } else { maximum.in_flight.min(policy.pipeline_parts()) },""")
# Prefer a usable 320px-class preview to a 40–100px network thumbnail. The
# stripped JPEG stays available for progressive painting. Never guess unindexed letters.
thumb_source = "vendor/mono-rs/crates/mono-proto-media/src/thumbs.rs"
append(thumb_source, """fn ambient_pick_preview(
    sizes: &[(String, i32, Option<Vec<u8>>)],
    exclude: Option<&str>,
) -> Option<(String, Option<Vec<u8>>)> {
    let candidates = || sizes.iter().filter(|(ty, area, bytes)|
        is_getfile_thumb_size(ty) && !thumb_has_inline_bytes(bytes) &&
        *area > 0 && Some(ty.as_str()) != exclude);
    candidates().filter(|(_, area, _)| *area >= 320 * 180)
        .min_by_key(|(_, area, _)| *area)
        .or_else(|| candidates().max_by_key(|(_, area, _)| *area))
        .map(|(ty, _, bytes)| (ty.clone(), bytes.clone()))
}
#[cfg(test)]
mod ambient_preview_tests {
    use super::*;
    #[test]
    fn smallest_adequate_real_network_preview() {
        let sizes = vec![
            ("s".into(), 90 * 60, None),
            ("m".into(), 320 * 180, None),
            ("x".into(), 800 * 450, None),
            ("i".into(), 640 * 480, Some(vec![1])),
        ];
        assert_eq!(ambient_pick_preview(&sizes, None).unwrap().0, "m");
        assert_eq!(ambient_pick_preview(&sizes, Some("m")).unwrap().0, "x");
        assert_eq!(ambient_pick_preview(&sizes[..1], None).unwrap().0, "s");
    }
}
""", "fn ambient_pick_preview(")
amend(thumb_source,
      """pub fn pick_getfile_preview(
    sizes: &[(String, i32, Option<Vec<u8>>)],
) -> Option<(String, Option<Vec<u8>>)> {""",
      """pub fn pick_getfile_preview(
    sizes: &[(String, i32, Option<Vec<u8>>)],
) -> Option<(String, Option<Vec<u8>>)> {
    if crate::profile::ambient_media_mode() {
        return ambient_pick_preview(sizes, None);
    }""")
amend(thumb_source,
      """pub fn pick_display_size(
    sizes: &[PhotoSize],
    thumb_ty: Option<&str>,
    full_ty: &str,
) -> Option<(String, Option<Vec<u8>>)> {""",
      """pub fn pick_display_size(
    sizes: &[PhotoSize],
    thumb_ty: Option<&str>,
    full_ty: &str,
) -> Option<(String, Option<Vec<u8>>)> {
    if crate::profile::ambient_media_mode() {
        // Full photo is deliberately excluded. An already selected network
        // thumb may also be the best display size; the inline peek never fetches it.
        return ambient_pick_preview(&collect_photo_sizes(sizes), Some(full_ty));
    }""")
# Metadata only: bounded shared dimensions, no file references or image payloads.
append(thumb_source, """type AmbientPreviewId = (bool, i64, i64);
type AmbientPreviewSizes = Vec<(String, i32)>;
#[derive(Default)]
struct AmbientPreviewIndex {
    items: std::collections::HashMap<AmbientPreviewId, AmbientPreviewSizes>,
    order: std::collections::VecDeque<AmbientPreviewId>,
}
fn ambient_preview_index() -> &'static std::sync::Mutex<AmbientPreviewIndex> {
    static INDEX: std::sync::OnceLock<std::sync::Mutex<AmbientPreviewIndex>> = std::sync::OnceLock::new();
    INDEX.get_or_init(Default::default)
}
pub fn ambient_clear_preview_index() {
    if let Ok(mut index) = ambient_preview_index().lock() {
        *index = AmbientPreviewIndex::default();
    }
}
pub fn ambient_register_preview_sizes<'a>(
    document: bool, id: i64, access_hash: i64, sizes: impl Iterator<Item = &'a PhotoSize>,
) {
    if !crate::profile::ambient_media_mode() { return; }
    let key = (document, id, access_hash);
    if ambient_preview_index().lock().ok().is_some_and(|index| index.items.contains_key(&key)) { return; }
    let candidates: AmbientPreviewSizes = sizes.filter_map(|size| {
        let (ty, w, h) = match size {
            PhotoSize::PhotoSize(s) => (&s.type_, s.w, s.h),
            PhotoSize::PhotoSizeProgressive(s) => (&s.type_, s.w, s.h),
            _ => return None,
        };
        (is_getfile_thumb_size(ty) && w > 0 && h > 0).then(|| (ty.clone(), w.saturating_mul(h)))
    }).take(16).collect();
    if candidates.is_empty() { return; }
    if let Ok(mut index) = ambient_preview_index().lock() {
        if index.items.contains_key(&key) { return; }
        while index.items.len() >= 2048 {
            if let Some(old) = index.order.pop_front() { index.items.remove(&old); } else { break; }
        }
        index.order.push_back(key);
        index.items.insert(key, candidates);
    }
}
std::thread_local! {
    static AMBIENT_PREVIEW_TARGET: std::cell::Cell<u32> = const { std::cell::Cell::new(0) };
}
pub fn ambient_with_preview_target<T>(target: u32, work: impl FnOnce() -> T) -> T {
    let target = match target { 160 | 320 | 640 => target, _ => 320 };
    struct Reset(u32);
    impl Drop for Reset { fn drop(&mut self) { AMBIENT_PREVIEW_TARGET.with(|slot| slot.set(self.0)); } }
    let _reset = Reset(AMBIENT_PREVIEW_TARGET.with(|slot| slot.replace(target)));
    work()
}
fn ambient_pick_indexed_size(sizes: &[(String, i32)], target: u32, exclude: Option<&str>) -> Option<String> {
    let area = (target * target * 9 / 16) as i32;
    let candidates = || sizes.iter().filter(|(ty, _)| Some(ty.as_str()) != exclude);
    candidates().filter(|(_, size)| *size >= area).min_by_key(|(_, size)| *size)
        .or_else(|| candidates().max_by_key(|(_, size)| *size)).map(|(ty, _)| ty.clone())
}
pub fn ambient_indexed_display(media: &crate::media_types::MediaRef) -> Option<crate::media_types::MediaLocation> {
    use crate::media_types::MediaLocation;
    let target = AMBIENT_PREVIEW_TARGET.with(|slot| slot.get());
    if target == 0 { return None; }
    let base = [&media.location, media.display_location.as_ref().unwrap_or(&media.location),
        media.thumb_location.as_ref().unwrap_or(&media.location)].into_iter().find(|loc|
        matches!(loc, MediaLocation::Photo { .. } | MediaLocation::Document { .. }))?;
    let key = match base {
        MediaLocation::Photo { id, access_hash, .. } => (false, *id, *access_hash),
        MediaLocation::Document { id, access_hash, .. } => (true, *id, *access_hash),
        _ => return None,
    };
    let exclude = match &media.location {
        MediaLocation::Photo { thumb_size, .. } => Some(thumb_size.as_str()),
        _ => None,
    };
    let index = ambient_preview_index().lock().ok()?;
    let letter = ambient_pick_indexed_size(index.items.get(&key)?, target, exclude)?;
    crate::location::with_thumb_size(base, &letter)
}
#[cfg(test)]
mod ambient_dynamic_preview_tests {
    use super::*;
    #[test]
    fn measured_size_classes_select_only_known_candidates() {
        let sizes = vec![("s".into(), 160 * 90), ("m".into(), 320 * 180), ("x".into(), 640 * 360)];
        assert_eq!(ambient_pick_indexed_size(&sizes, 160, None).as_deref(), Some("s"));
        assert_eq!(ambient_pick_indexed_size(&sizes, 320, None).as_deref(), Some("m"));
        assert_eq!(ambient_pick_indexed_size(&sizes, 640, None).as_deref(), Some("x"));
        assert_eq!(ambient_pick_indexed_size(&sizes, 640, Some("x")).as_deref(), Some("m"));
    }
}
""", "struct AmbientPreviewIndex")
index_source = "vendor/mono-rs/crates/mono-proto-media/src/index.rs"
amend(index_source,
      """    photo: &mono_proto::latest::api::PhotoConstructor,
    thumb_size: String,
    inline: Option<Vec<u8>>,
) -> MediaLocation {
    if let Some(bytes) = inline {""",
      """    photo: &mono_proto::latest::api::PhotoConstructor,
    thumb_size: String,
    inline: Option<Vec<u8>>,
) -> MediaLocation {
    crate::thumbs::ambient_register_preview_sizes(false, photo.id, photo.access_hash,
        vector_boxed_items(&photo.sizes));
    if let Some(bytes) = inline {""")
amend(index_source,
      """    doc: &mono_proto::latest::api::DocumentConstructor,
    thumb_size: String,
    inline: Option<Vec<u8>>,
) -> MediaLocation {
    if let Some(bytes) = inline {""",
      """    doc: &mono_proto::latest::api::DocumentConstructor,
    thumb_size: String,
    inline: Option<Vec<u8>>,
) -> MediaLocation {
    if let Some(sizes) = doc.thumbs.as_ref() {
        crate::thumbs::ambient_register_preview_sizes(true, doc.id, doc.access_hash, vector_boxed_items(sizes));
    }
    if let Some(bytes) = inline {""")
location_source = "vendor/mono-rs/crates/mono-proto-media/src/location.rs"
amend(location_source,
      """        MediaDownloadKind::Display => {
            if let Some(loc) = &media.display_location""",
      """        MediaDownloadKind::Display => {
            if let Some(loc) = crate::thumbs::ambient_indexed_display(media) {
                let mut copy = media.clone();
                copy.cache_key = format!("{}:display:{}", media.cache_key, location_thumb_size(&loc).unwrap_or(""));
                copy.location = loc;
                copy.file_size = None;
                return Ok(copy);
            }
            if let Some(loc) = &media.display_location""")
client_download = "vendor/mono-rs/crates/mono-proto-client/src/media_download.rs"
append(client_download, """/// Immutable network artwork identity; never reuse an inline or peer-avatar alias.
pub fn ambient_display_identity(handle: u64, chat_id: i64, message_id: i32) -> Option<String> {
    if message_id <= 0 { return None; }
    let client = get_client(handle).ok()?;
    let data = client.data.lock();
    if data.session_dead || data.user_id.is_none() { return None; }
    let indexed = data.media.get(&(chat_id, message_id))?;
    let display = media::media_for_download(indexed, media::MediaDownloadKind::Display).ok()?;
    match &display.location {
        media::MediaLocation::Photo { id, access_hash, thumb_size, .. } =>
            Some(format!("photo:{id}:{access_hash}:{thumb_size}")),
        media::MediaLocation::Document { id, access_hash, thumb_size, .. } =>
            Some(format!("doc:{id}:{access_hash}:{thumb_size}")),
        _ => None,
    }
}
""", "pub fn ambient_display_identity(")
append(ffi, """#[uniffi::export]
pub fn ambient_clear_preview_index() {
    proto_media::thumbs::ambient_clear_preview_index();
}
#[uniffi::export]
pub fn ambient_display_identity(handle: u64, chat_id: i64, message_id: i32, target: u32) -> Option<String> {
    proto_media::thumbs::ambient_with_preview_target(target, ||
        mono_proto_client::media_download::ambient_display_identity(handle, chat_id, message_id))
}
""", "pub fn ambient_display_identity(")
amend(client_download,
      "    let dest = Path::new(&dest_path);\n    let first = download_media_range_on_lane",
      """    // Only known large, complete user downloads benefit from a wide pipeline.
    // Preview and unknown-size requests must not send speculative requests past EOF.
    let _small_file = (mono_proto_media::profile::ambient_media_mode()
        && profile == media::DownloadProfile::User
        && media.file_size.is_none_or(|size| size < 2 * 1024 * 1024))
        .then(|| media::bind_download_profile(media::DownloadProfile::Ordinary));
    let dest = Path::new(&dest_path);
    mono_proto_media::download::ambient_prepare_preview(
        media.file_size, media::location_is_inline(&media.location))?;
    let first = download_media_range_on_lane""")
amend(client_download,
      """                drop(admission);
                cdn_or_origin(""",
      """                drop(admission);
                if let Some(start) = offset
                    && mono_proto_media::download::ambient_capture_active(dest) {
                    if mono_proto_media::download::ambient_complete_preview_active() {
                        return Err(MtprotoError::Message("ambient preview requires file sink".into()));
                    }
                    // A reduced wire retry may redirect after the requested start.
                    // Never publish that suffix as if it were the complete range.
                    return cdn_or_origin(
                        || {
                            if job.offset != start {
                                return Err(MtprotoError::Message("CDN range start changed".into()));
                            }
                            let _cdn_admission = client.policy.admit_download(job.dc_id, large)?;
                            follow_cdn_redirect_bounded(handle, api_id, dest, &job, true)
                        },
                        || {
                            mono_proto_runtime::request_control::check()
                                .map_err(|e| MtprotoError::Message(e.to_string()))?;
                            let _admission = client.policy.admit_download(target_dc, large)?;
                            download_media_range_on_lane_dc(
                                handle, client, home, api_id, media, dest, offset, target_dc,
                            )
                        },
                    );
                }
                cdn_or_origin(""")
append(ffi, """#[uniffi::export]
pub fn set_ambient_media_mode(enabled: bool) {
    proto_media::profile::set_ambient_media_mode(enabled);
}
""", "pub fn set_ambient_media_mode(")
# Add the byte-returning bridge. Inline/CDN paths retain the existing file sink
# and are read with an explicit bound; all failures propagate normally.
append(ffi, """#[uniffi::export]
pub fn download_message_media_chunk_bytes(
    handle: u64, chat_id: i64, message_id: i32, dest_path: String, offset: i64,
    expected_key: String,
) -> Result<Vec<u8>, MtprotoError> {
    download_message_media_window_bytes(handle, chat_id, message_id, dest_path, offset, expected_key, 1)
}

#[uniffi::export]
pub fn download_message_media_window_bytes(
    handle: u64, chat_id: i64, message_id: i32, dest_path: String, offset: i64,
    expected_key: String, parts: u32,
) -> Result<Vec<u8>, MtprotoError> {
    use std::io::Read;
    const PART: usize = 512 * 1024;
    if !(1..=2).contains(&parts) {
        return Err(MtprotoError::Message("invalid media window width".into()));
    }
    let limit = PART * parts as usize;
    if offset < 0 || offset % PART as i64 != 0 {
        return Err(MtprotoError::Message("invalid media range offset".into()));
    }
    let destination = std::path::Path::new(&dest_path);
    let (path, captured) = proto_media::download::ambient_capture_range_bounded(destination, limit as u64, || {
        mono_proto_client::media_download::download_message_media_range_checked(
            handle, chat_id, message_id, dest_path.clone(),
            proto_media::location::MediaDownloadKind::Full, Some(offset),
            if expected_key.is_empty() { None } else { Some(expected_key.as_str()) },
        )
    })?;
    let bytes = if let Some(bytes) = captured { bytes } else {
        if std::path::Path::new(&path) != destination {
            return Err(MtprotoError::Message("unexpected range destination".into()));
        }
        let mut bytes = Vec::with_capacity(limit);
        std::fs::File::open(destination)
            .map_err(|e| MtprotoError::Message(e.to_string()))?
            .take((limit + 1) as u64)
            .read_to_end(&mut bytes)
            .map_err(|e| MtprotoError::Message(e.to_string()))?;
        bytes
    };
    if bytes.is_empty() || bytes.len() > limit {
        return Err(MtprotoError::Message("invalid captured media range size".into()));
    }
    Ok(bytes)
}
""", "pub fn download_message_media_chunk_bytes(")
# Complete previews reuse the bounded range sink only with an exact native file size.
append(ffi, """#[uniffi::export]
pub fn download_message_preview_bytes(
    handle: u64, chat_id: i64, message_id: i32, dest_path: String, target: u32,
) -> Result<Vec<u8>, MtprotoError> {
    let destination = std::path::Path::new(&dest_path);
    proto_media::thumbs::ambient_with_preview_target(target, || {
        proto_media::download::ambient_capture_complete_preview(destination, || {
            mono_proto_client::media_download::download_message_media_range_checked(
                handle, chat_id, message_id, dest_path.clone(),
                proto_media::location::MediaDownloadKind::Display, Some(0), None,
            )
        })
    })
}
#[uniffi::export]
pub fn download_message_preview_file(
    handle: u64, chat_id: i64, message_id: i32, dest_path: String, target: u32,
) -> Result<String, MtprotoError> {
    proto_media::thumbs::ambient_with_preview_target(target, || {
        mono_proto_client::media_download::download_message_media_range_checked(
            handle, chat_id, message_id, dest_path,
            proto_media::location::MediaDownloadKind::Display, None, None,
        )
    })
}

#[cfg(target_os = "android")]
#[allow(unsafe_code)]
#[jni::jni_mangle("com.ambient.tv.data.telegram.AmbientMonogramJni")]
pub extern "system" fn downloadPreview<'caller>(
    mut unowned_env: jni::EnvUnowned<'caller>,
    _this: jni::objects::JObject<'caller>,
    handle: jni::sys::jlong,
    chat_id: jni::sys::jlong,
    message_id: jni::sys::jint,
    destination: jni::objects::JString<'caller>,
    target: jni::sys::jint,
) -> jni::objects::JByteArray<'caller> {
    unowned_env.with_env(|env| -> jni::errors::Result<_> {
        let path = destination.try_to_string(env)?;
        match download_message_preview_bytes(handle as u64, chat_id, message_id, path, target as u32) {
            Ok(bytes) => env.byte_array_from_slice(&bytes),
            Err(error) => {
                let code = match &error {
                    MtprotoError::UnknownClient => "unknown-client",
                    MtprotoError::PasswordRequired => "password-required",
                    MtprotoError::RegistrationRequired => "registration-required",
                    MtprotoError::Message(message) if message.eq_ignore_ascii_case("cancelled") => "cancelled",
                    MtprotoError::Message(_) => "rpc",
                };
                let description = format!("{code}:{error}");
                let message = jni::strings::JNIString::from(description.as_str());
                env.throw_new(jni::jni_str!("com/ambient/tv/data/telegram/AmbientMonogramJniFailure"), message)?;
                Ok(jni::objects::JByteArray::null())
            }
        }
    }).resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
""", "pub fn download_message_preview_bytes(")
# Hot-path JNI uses the same validated RPC as UniFFI. The player and cache
# already require JVM byte arrays; copying directly into the final byte array
# avoids the intermediate UniFFI RustBuffer/JNA lifting without an extra
# DirectByteBuffer -> byte[] copy. Authentication and cancellation stay shared.
append(ffi, """#[cfg(target_os = "android")]
#[allow(unsafe_code)]
#[jni::jni_mangle("com.ambient.tv.data.telegram.AmbientMonogramJni")]
pub extern "system" fn downloadMediaRange<'caller>(
    mut unowned_env: jni::EnvUnowned<'caller>,
    _this: jni::objects::JObject<'caller>,
    handle: jni::sys::jlong,
    chat_id: jni::sys::jlong,
    message_id: jni::sys::jint,
    destination: jni::objects::JString<'caller>,
    offset: jni::sys::jlong,
    expected_key: jni::objects::JString<'caller>,
    parts: jni::sys::jint,
) -> jni::objects::JByteArray<'caller> {
    unowned_env.with_env(|env| -> jni::errors::Result<_> {
        let path = destination.try_to_string(env)?;
        let expected = expected_key.try_to_string(env)?;
        match download_message_media_window_bytes(handle as u64, chat_id, message_id, path, offset, expected, parts as u32) {
            Ok(bytes) => env.byte_array_from_slice(&bytes),
            Err(error) => {
                let code = match &error {
                    MtprotoError::UnknownClient => "unknown-client",
                    MtprotoError::PasswordRequired => "password-required",
                    MtprotoError::RegistrationRequired => "registration-required",
                    MtprotoError::Message(message) if message.eq_ignore_ascii_case("cancelled") => "cancelled",
                    MtprotoError::Message(_) => "rpc",
                };
                let description = format!("{code}:{error}");
                let message = jni::strings::JNIString::from(description.as_str());
                env.throw_new(jni::jni_str!("com/ambient/tv/data/telegram/AmbientMonogramJniFailure"), message)?;
                Ok(jni::objects::JByteArray::null())
            }
        }
    }).resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
""", "pub extern \"system\" fn downloadMediaRange")
# Write directly into two final JVM part arrays; retain the old symbol as a compatibility fallback.
append(ffi, """#[cfg(target_os = "android")]
#[allow(unsafe_code)]
#[jni::jni_mangle("com.ambient.tv.data.telegram.AmbientMonogramJni")]
pub extern "system" fn downloadMediaParts<'caller>(
    mut unowned_env: jni::EnvUnowned<'caller>,
    _this: jni::objects::JObject<'caller>,
    handle: jni::sys::jlong,
    chat_id: jni::sys::jlong,
    message_id: jni::sys::jint,
    destination: jni::objects::JString<'caller>,
    offset: jni::sys::jlong,
    expected_key: jni::objects::JString<'caller>,
    first: jni::objects::JByteArray<'caller>,
    second: jni::objects::JByteArray<'caller>,
) -> jni::sys::jint {
    unowned_env.with_env(|env| -> jni::errors::Result<_> {
        const PART: usize = 512 * 1024;
        let first_len = env.get_array_length(&first)? as usize;
        let second_len = env.get_array_length(&second)? as usize;
        let path = destination.try_to_string(env)?;
        let expected = expected_key.try_to_string(env)?;
        let result = if first_len != PART || !(1..=PART).contains(&second_len) {
            Err(MtprotoError::Message("invalid media part array lengths".into()))
        } else {
            download_message_media_window_bytes(handle as u64, chat_id, message_id, path, offset, expected, 2)
                .and_then(|bytes| {
                    proto_media::download::ambient_validate_part_lengths(bytes.len(), first_len, second_len)?;
                    Ok(bytes)
                })
        };
        match result {
            Ok(bytes) => {
                // SAFETY: u8 and JNI jbyte (i8) have identical size/alignment;
                // every bit pattern is valid and the borrowed slice stays live.
                let signed = unsafe { std::slice::from_raw_parts(bytes.as_ptr().cast::<jni::sys::jbyte>(), bytes.len()) };
                env.set_byte_array_region(&first, 0, &signed[..first_len])?;
                env.set_byte_array_region(&second, 0, &signed[first_len..])?;
                Ok(bytes.len() as jni::sys::jint)
            }
            Err(error) => {
                let code = match &error {
                    MtprotoError::UnknownClient => "unknown-client",
                    MtprotoError::PasswordRequired => "password-required",
                    MtprotoError::RegistrationRequired => "registration-required",
                    MtprotoError::Message(message) if message.eq_ignore_ascii_case("cancelled") => "cancelled",
                    MtprotoError::Message(_) => "rpc",
                };
                let description = format!("{code}:{error}");
                env.throw_new(jni::jni_str!("com/ambient/tv/data/telegram/AmbientMonogramJniFailure"), jni::strings::JNIString::from(description.as_str()))?;
                Ok(0)
            }
        }
    }).resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
""", "pub extern \"system\" fn downloadMediaParts")
# An optional CPU-specific Android build must not pass ARM flags to the
# host Rust compiler used to generate UniFFI Kotlin bindings.
upstream_build = "native/mtproto/build.gradle.kts"
amend(upstream_build,
      '        inputs.property("abis", abis)',
      '''        inputs.property("abis", abis)
        val androidRustFlags = providers.environmentVariable("MONOGRAM_ANDROID_RUSTFLAGS").orElse("").get()
        inputs.property("ambientAndroidRustFlags", androidRustFlags)''')
amend(upstream_build,
      '                        pb.environment()["CARGO_BUILD_JOBS"] = jobs.toString()',
      '''                        pb.environment()["CARGO_BUILD_JOBS"] =
                            System.getenv("CARGO_BUILD_JOBS")?.takeIf { it.toIntOrNull()?.let { n -> n > 0 } == true }
                                ?: jobs.toString()
                        // Android-only flags: also align 32-bit ELF LOAD segments.
                        val alignment = "-C link-arg=-Wl,-z,max-page-size=16384"
                        val encoded = pb.environment()["CARGO_ENCODED_RUSTFLAGS"]
                        if (encoded != null && androidRustFlags.isBlank()) {
                            pb.environment()["CARGO_ENCODED_RUSTFLAGS"] =
                                listOf(encoded, "-C", "link-arg=-Wl,-z,max-page-size=16384")
                                    .filter { it.isNotEmpty() }.joinToString(31.toChar().toString())
                        } else {
                            // CPU-specific ABI validation is performed by the builder.
                            // PGO flags may target any explicitly selected single ABI.
                            pb.environment()["RUSTFLAGS"] =
                                listOf(androidRustFlags.ifBlank { pb.environment()["RUSTFLAGS"].orEmpty() }, alignment)
                                    .filter { it.isNotBlank() }.joinToString(" ")
                            pb.environment().remove("CARGO_ENCODED_RUSTFLAGS")
                        }''')


amend(range_output,
      """                if download_cancelled(cancellation_path) {
                    return Err(MtprotoError::Message("cancelled".into()));
                }
                if should_pause_optional(request_profile()) {""",
      """                if ambient_range_cancelled(cancellation_path) {
                    return Err(MtprotoError::Message("cancelled".into()));
                }
                if should_pause_optional(request_profile()) {""")
amend(range_output,
      """                for (index, response) in responses.into_iter().enumerate() {
                    if download_cancelled(cancellation_path) {""",
      """                for (index, response) in responses.into_iter().enumerate() {
                    if ambient_range_cancelled(cancellation_path) {""")

# Prefer a media lane already connected to the file's DC: a cold lane costs several
# round trips before the first byte. Gate fairness and lease checks stay upstream's.
lanes = "vendor/mono-rs/crates/mono-proto-client/src/lanes.rs"
media_lane = "vendor/mono-rs/crates/mono-proto-client/src/media_lane.rs"
transfer_policy = "vendor/mono-rs/crates/mono-proto-runtime/src/transfer_policy.rs"
with optional("warm media lane first"):
    amend(lanes,
          """pub fn lock_media_lane(client: &Client) -> Result<LaneLease<'_>, MtprotoError> {
    let class = scheduler::current_class();""",
          """pub fn lock_media_lane(client: &Client) -> Result<LaneLease<'_>, MtprotoError> {
    lock_media_lane_for_dc(client, None)
}

pub fn lock_media_lane_for_dc(client: &Client, dc: Option<i32>) -> Result<LaneLease<'_>, MtprotoError> {
    let class = scheduler::current_class();""")
    amend(lanes,
          """                for lane in client.media.iter().take(open) {
                    if let Some(lease) = lane.try_lease(class) {
                        return Ok(lease);""",
          """                // Probe without holding the lane lock across acquisition.
                if let Some(dc) = dc {
                    for lane in client.media.iter().take(open) {
                        let warm = lane.io.try_lock().is_some_and(|io| io.snapshot.dc_id == dc && io.transport.is_some());
                        if warm && let Some(lease) = lane.try_lease(class) {
                            return Ok(lease);
                        }
                    }
                }
                for lane in client.media.iter().take(open) {
                    if let Some(lease) = lane.try_lease(class) {
                        return Ok(lease);""")
    amend(media_lane, "        let mut io = lock_media_lane(client)?;",
          "        let mut io = crate::lanes::lock_media_lane_for_dc(client, Some(target_dc))?;")
with optional("promoted request overtakes in the download queue"):
    amend(transfer_policy,
          """            let lanes = self.account_media_lanes();
            let limits = *self.queue_limits.lock();""",
          """            if let Some(promoted) = crate::request_control::promoted_class()
                && let Some(waiter) = active.waiters.iter_mut().find(|waiter| waiter.ticket == ticket) {
                waiter.priority = waiter.priority.min(promoted.priority());
            }
            let lanes = self.account_media_lanes();
            let limits = *self.queue_limits.lock();""")

# The selected native library has no Gradle project dependencies. Avoid configuring the
# whole Android app or resolving its unrelated plugin markers, including Compose. Ambient
# TV provisions the required JDK before invoking Gradle, so no toolchain resolver either.
upstream_settings = "settings.gradle.kts"
source = load(upstream_settings)
if '":native:mtproto"' not in source:
    mismatch(upstream_settings, "no :native:mtproto project")
source = re.sub(r"(?m)^[ \t]*id\(\"org\.gradle\.toolchains\.foojay-resolver[^\n]*\n", "", source)
source = re.sub(r"(?m)^include\([^)]*\)\n*|^// Ambient TV: only the native library[^\n]*\n", "", source)
changes[root / upstream_settings] = (source.rstrip("\n") + "\n\n// Ambient TV: only the native library participates "
                                     'in this build.\ninclude(":native:mtproto")\n')
library_plugin = "alias(libs.plugins.android.library) apply false"
if library_plugin not in load("build.gradle.kts"):
    mismatch("build.gradle.kts", "no Android library plugin")
if load("build.gradle.kts").count("alias(") != 1:
    changes[root / "build.gradle.kts"] = "plugins {\n    " + library_plugin + "\n}\n"
else:
    changes[root / "build.gradle.kts"] = load("build.gradle.kts")

# Opt-in bounded CDN receiver. No whole-file fallback for a range. Every byte
# is decrypted at its absolute offset and covered by the server's SHA-256 hashes.
amend(media_lane,
      """    if job.offset != 0 {
        return Err(MtprotoError::Message("CDN resume requires origin download".into()));
    }
    let client = get_client(handle)?;""",
      """    follow_cdn_redirect_bounded(handle, api_id, dest, job, false)
}

fn follow_cdn_redirect_bounded(
    handle: u64, api_id: i32, dest: &Path, job: &media::CdnRedirect, range: bool,
) -> Result<String, MtprotoError> {
    if (!range && job.offset != 0) || job.offset < 0 ||
        (range && job.offset % mono_proto_media::download::AMBIENT_RANGE_LIMIT as i64 != 0) {
        return Err(MtprotoError::Message("CDN resume requires origin download".into()));
    }
    let client = get_client(handle)?;""")
amend(media_lane,
      """            receive_cdn_parts(
                job,
                dest,
                &staged,
                |offsets, consume| {""",
      """            receive_cdn_parts_dispatch(
                job,
                dest,
                &staged,
                range,
                |offsets, consume| {""")
append(media_lane, """fn receive_cdn_parts_dispatch(
    job: &media::CdnRedirect,
    dest: &Path,
    staged: &media::StagedDownload,
    range: bool,
    fetch: impl FnMut(Vec<i64>, &mut CdnPartConsumer<'_>) -> Result<(), MtprotoError>,
    reupload: impl FnMut(Vec<u8>) -> Result<(), MtprotoError>,
) -> Result<(), MtprotoError> {
    if range { receive_cdn_range(job, dest, staged, fetch, reupload) }
    else { receive_cdn_parts(job, dest, staged, fetch, reupload) }
}
/// Collect one bounded playback range in memory, one verified CDN part at a time.
fn receive_cdn_range(
    job: &media::CdnRedirect,
    dest: &Path,
    staged: &media::StagedDownload,
    mut fetch: impl FnMut(Vec<i64>, &mut CdnPartConsumer<'_>) -> Result<(), MtprotoError>,
    mut reupload: impl FnMut(Vec<u8>) -> Result<(), MtprotoError>,
) -> Result<(), MtprotoError> {
    let limit = mono_proto_media::download::ambient_range_capacity(dest) as usize;
    let mut memory = Vec::new();
    let mut offset = job.offset;
    while memory.len() < limit {
        let mut reuploads = 0;
        let part = loop {
            check_cdn_cancelled(dest)?;
            let mut received = None;
            fetch(vec![offset], &mut |at, result| {
                if at == offset { received = Some(result); }
                Ok(None)
            })?;
            match received.ok_or_else(|| MtprotoError::Message("missing CDN batch result".into()))?? {
                Ok(bytes) => break bytes,
                Err(token) => {
                    if reuploads >= 3 {
                        return Err(MtprotoError::Message("CDN reupload limit exceeded".into()));
                    }
                    reuploads += 1;
                    reupload(token)?;
                }
            }
        };
        let part = verify_and_decrypt_cdn_part(job, dest, offset, part)?;
        if memory.len().saturating_add(part.len()) > limit {
            return Err(MtprotoError::Message("CDN range exceeds limit".into()));
        }
        memory.extend_from_slice(&part);
        if part.len() < CDN_CHUNK as usize { break; }
        offset = offset.checked_add(part.len() as i64)
            .ok_or_else(|| MtprotoError::Message("CDN offset overflow".into()))?;
        media::notify_progress(&dest.display().to_string(), offset, 0);
    }
    mono_proto_media::download::ambient_stage_range(dest, staged.path(), memory);
    Ok(())
}
""", "fn receive_cdn_parts_dispatch(")
append(ffi, """#[uniffi::export]
pub fn set_ambient_cdn_ranges(enabled: bool) {
    proto_media::download::set_ambient_cdn_ranges(enabled);
}
""", "pub fn set_ambient_cdn_ranges(")


append(ffi, """// Present only in instrumented Android builds. Keep the profile inside
// the application-private files directory; the app supplies a stable path.
#[cfg(all(target_os = "android", ambient_pgo_generate))]
#[allow(unsafe_code)]
#[jni::jni_mangle("com.ambient.tv.data.telegram.AmbientMonogramJni")]
pub extern "system" fn flushPgoProfile<'caller>(
    mut unowned_env: jni::EnvUnowned<'caller>,
    _this: jni::objects::JObject<'caller>,
    destination: jni::objects::JString<'caller>,
) -> jni::sys::jint {
    unsafe extern "C" {
        fn __llvm_profile_set_filename(name: *const std::ffi::c_char);
        fn __llvm_profile_write_file() -> std::ffi::c_int;
    }
    static PATH: std::sync::OnceLock<std::ffi::CString> = std::sync::OnceLock::new();
    static WRITE: std::sync::Mutex<()> = std::sync::Mutex::new(());
    unowned_env.with_env(|env| -> jni::errors::Result<_> {
        let path = destination.try_to_string(env)?;
        let Ok(path) = std::ffi::CString::new(path) else { return Ok(-1); };
        let Ok(_lock) = WRITE.lock() else { return Ok(-1); };
        let path = PATH.get_or_init(|| path);
        // PATH owns the filename for the lifetime of the LLVM runtime.
        unsafe {
            __llvm_profile_set_filename(path.as_ptr());
            Ok(__llvm_profile_write_file())
        }
    }).resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}
""", "pub extern \"system\" fn flushPgoProfile")


append(ffi, """#[uniffi::export]
pub fn ambient_cpu_features() -> String {
    #[cfg(target_arch = "aarch64")]
    { return format!("aarch64 neon={} aes={} sha2={}",
        std::arch::is_aarch64_feature_detected!("neon"),
        std::arch::is_aarch64_feature_detected!("aes"),
        std::arch::is_aarch64_feature_detected!("sha2")); }
    #[cfg(any(target_arch = "x86", target_arch = "x86_64"))]
    { return format!("{} aes={} sha={} ssse3={} avx2={}", std::env::consts::ARCH,
        std::arch::is_x86_feature_detected!("aes"),
        std::arch::is_x86_feature_detected!("sha"),
        std::arch::is_x86_feature_detected!("ssse3"),
        std::arch::is_x86_feature_detected!("avx2")); }
    #[allow(unreachable_code)]
    std::env::consts::ARCH.to_owned()
}
""", "pub fn ambient_cpu_features(")
append(media_lane, """#[cfg(test)]
mod ambient_bounded_cdn_tests {
    use super::*;
    use mono_proto::latest::api::FileHashConstructor;
    use sha2::{Digest, Sha256};
    #[test]
    fn bounded_cdn_nonzero_offset_never_returns_unverified_bytes() {
        let start = 512 * 1024_i64;
        let part_size = CDN_CHUNK as usize;
        let total = 512 * 1024;
        let plain = vec![37_u8; total];
        let job = media::CdnRedirect {
            dc_id: 203, file_token: vec![1], encryption_key: vec![7; 32],
            encryption_iv: vec![9; 16], offset: start,
            file_hashes: plain.chunks(part_size).enumerate().map(|(i, part)| {
                FileHash::FileHash(FileHashConstructor {
                    offset: start + (i * part_size) as i64,
                    limit: part.len() as i32, hash: Sha256::digest(part).to_vec(),
                })
            }).collect(),
        };
        let root = std::env::temp_dir().join(format!("ambient-cdn-bounded-{}-{:?}", std::process::id(), std::thread::current().id()));
        std::fs::create_dir_all(&root).unwrap();
        let dest = root.join("chunk");
        for corrupt in [false, true] {
            let mut offsets = Vec::new();
            let result = mono_proto_media::download::ambient_capture_range(&dest, || {
                let staged = media::StagedDownload::new(&dest)?;
                receive_cdn_range(&job, &dest, &staged, |requested, consume| {
                    let offset = requested[0];
                    let at = usize::try_from(offset - start).unwrap();
                    assert!(at < total);
                    offsets.push(offset);
                    let mut encrypted = plain[at..(at + part_size).min(total)].to_vec();
                    media::decrypt_cdn_part(&job.encryption_key, &job.encryption_iv, offset, &mut encrypted)?;
                    if corrupt { encrypted[0] ^= 1; }
                    consume(offset, Ok(Ok(encrypted))).map(|_| ())
                }, |_| panic!("unexpected reupload"))?;
                assert!(!staged.path().exists());
                staged.publish(&dest)
            });
            if corrupt {
                assert!(result.is_err());
            } else {
                assert_eq!(result.unwrap().1.unwrap(), plain);
                assert_eq!(offsets.len(), total.div_ceil(part_size));
            }
            assert!(!dest.exists());
        }
        std::fs::remove_dir_all(root).unwrap();
    }
}

""", "mod ambient_bounded_cdn_tests")
# Prevent the raw and typed batch result vectors from retaining an entire
# multi-gigabyte file. Keep the sliding window full for bounded refills, then
# continue on the same live lane/session with the next missing offset.
amend(media_lane,
      """            media::download_in_flight(),
            None,
            |_init_first, requests, on_chunk| {""",
      """            media::download_in_flight(),
            if mono_proto_media::profile::ambient_media_mode() {
                Some(media::download_in_flight().min(4))
            } else { None },
            |_init_first, requests, on_chunk| {""")

# UniFFI's generated namespace loader honors this property. Keep the explicit
# JNI load on the exact same absolute path so a Full APK cannot load a second
# bundled copy of the Rust runtime after selecting an external package.
native_loader = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeLoader.kt"
amend(native_loader,
      '        System.loadLibrary("monogram_mtproto")',
      '''        val override = System.getProperty("uniffi.component.monogram_mtproto.libraryOverride")
        if (override == null) System.loadLibrary("monogram_mtproto")
        else {
            val library = File(override)
            require(library.isAbsolute && library.isFile && library.name == "libmonogram_mtproto.so")
            System.load(library.absolutePath)
        }''')

# Ambient TV reaches only these UniFFI functions: through the MtprotoNative facade,
# directly from MonogramNativeBackend, and libraryVersion from MtprotoNativeLoader.
# Every other upstream #[uniffi::export] stays an ordinary Rust function. Exported
# FFI symbols are link roots, so LTO keeps their whole call graph; the generated
# Kotlin bindings are kept in full by the AAR's R8 rule. Unexporting removes both.
# Upstream behaviour of everything Ambient TV calls is unchanged.
AMBIENT_UNIFFI_EXPORTS = frozenset({
    "accept_login_token", "acknowledge_update_batch", "ambient_clear_preview_index",
    "ambient_cpu_features", "ambient_display_identity", "bind_request_control",
    "cancel_request_control", "check_password", "connect", "create_client",
    "create_encrypted_client", "create_request_control", "destroy_client",
    "download_message_display", "download_message_media",
    "download_message_media_window_bytes", "download_message_preview_bytes",
    "download_message_preview_file", "download_message_thumb", "drain_updates",
    "export_login_token", "get_chats", "get_history_page", "get_message", "is_authorized",
    "join_chat", "leave_chat", "library_version", "load_more_chats", "logout",
    "peek_message_inline_thumb", "peek_peer_inline_thumb", "pending_update_batches",
    "perf_set_enabled", "perf_snapshot", "poll_login_token", "promote_request_control",
    "release_request_control", "resend_auth_code", "resolve_username", "search_global",
    "search_global_filtered", "search_messages_page", "send_auth_code",
    "set_ambient_cdn_ranges", "set_ambient_media_mode", "set_dispatch_class",
    "set_download_chunk_kib", "set_download_concurrency", "set_init_connection_info",
    "sign_in", "start_updates",
})
# MtprotoNative facade methods Ambient TV calls. Their overrides must not reach an
# unexported function. scripts/tests/test_monogram_export_trim.py keeps both lists
# in step with app/src/monogram.
AMBIENT_FACADE_METHODS = frozenset({
    "acceptLoginToken", "acknowledgeUpdateBatch", "checkPassword", "connect", "createClient",
    "destroyClient", "downloadMessageDisplay", "downloadMessageThumb", "drainUpdateBatches",
    "exportLoginToken", "getChats", "getHistoryPage", "getMessage", "isAuthorized", "joinChat",
    "leaveChat", "loadMoreChats", "logout", "peekMessageInlineThumb", "peekPeerInlineThumb",
    "pendingUpdateBatches", "pollLoginToken", "resendAuthCode", "resolveUsername",
    "searchGlobal", "searchMessagesPage", "sendAuthCode", "setDispatchClass",
    "setDownloadChunkKib", "setDownloadConcurrency", "setInitConnectionInfo", "signIn",
    "startUpdates",
})
uniffi_facade = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeUniFfi.kt"
uniffi_interface = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNative.kt"
UNEXPORTED_MARKER = "Ambient TV: not exported by this build"


def kotlin_camel(name: str) -> str:
    head, *rest = name.split("_")
    return head + "".join(part[:1].upper() + part[1:] for part in rest)


def kotlin_scan(source: str, start: int, stop) -> int:
    """Index of the first character at bracket depth 0 for which stop(index) holds.

    Skips string literals (including templates) and comments, so brackets inside them
    do not count. Raises on unbalanced input, which fails the patch closed."""
    depth, i, n = 0, start, len(source)
    while i < n:
        c = source[i]
        if source.startswith("//", i):
            i = source.index("\n", i)
            continue
        if source.startswith("/*", i):
            i = source.index("*/", i) + 2
            continue
        if c == '"':
            if source.startswith('"""', i):
                i = source.index('"""', i + 3) + 3
                continue
            i += 1
            while source[i] != '"':
                i += 2 if source[i] == "\\" else 1
            i += 1
            continue
        if c == "'":
            i += 1
            while source[i] != "'":
                i += 2 if source[i] == "\\" else 1
            i += 1
            continue
        if depth == 0 and stop(i):
            return i
        if c in "([{":
            depth += 1
        elif c in ")]}":
            depth -= 1
            if depth < 0:
                raise SystemExit("Unbalanced Kotlin source in pinned Monogram facade")
        i += 1
    raise SystemExit("Unexpected end of pinned Monogram Kotlin facade")


def kotlin_members(source: str, prefix: str) -> dict:
    """Map member name -> (start, params_end, header_end, end) for 4-space members."""
    members = {}
    for match in re.finditer(r"(?m)^    " + prefix + r"fun ([A-Za-z0-9_]+)\(", source):
        name = match.group(1)
        if name in members:
            raise SystemExit(f"Unexpected overloaded Monogram facade member {name}")
        params_end = kotlin_scan(source, match.end(), lambda i: source[i] == ")") + 1
        # Return type, then '=' (expression body), '{' (block body) or end of line.
        header_end = kotlin_scan(source, params_end,
                                 lambda i: source[i] in "={" or source[i] == "\n" and
                                 not source[params_end:i].strip().endswith(":"))
        if source[header_end] == "{":
            end = kotlin_scan(source, header_end + 1, lambda i: source[i] == "}") + 1
        elif source[header_end] == "=":
            # An expression body ends at a depth-0 line break before a blank line or the
            # next 4-space member (continuation lines are indented further).
            end = kotlin_scan(source, header_end + 1,
                              lambda i: source[i] == "\n" and
                              not source[i + 1:].startswith("     "))
        else:
            end = header_end
        members[name] = (match.start(), params_end, header_end, end)
    return members


def trim_uniffi_exports() -> None:
    # Upstream spreads its exports over several files.
    sources = {path: changes.get(path, path.read_text(encoding="utf-8"))
               for path in sorted((root / ffi).parent.glob("*.rs")) if path.stem not in UNUSED_RUST_MODULES}
    sources = {path: text for path, text in sources.items()
               if "#[uniffi::export]" in text or UNEXPORTED_MARKER in text or path == root / ffi}
    attributes = sum(text.count("#[uniffi::export]") for text in sources.values())
    exported = re.compile(r"#\[uniffi::export\]\n((?:#\[allow\([a-z_:, ]+\)\]\n)*pub (?:async )?fn ([a-z0-9_]+)\()")
    found = [item for text in sources.values() for item in exported.findall(text)]
    if len(found) != attributes:
        raise SystemExit("Unexpected pinned UniFFI export form in native/mtproto-rs/src")
    names = {name for _, name in found}
    missing = sorted(AMBIENT_UNIFFI_EXPORTS - names)
    if missing:
        raise SystemExit(f"Pinned Monogram no longer exports {missing} needed by Ambient TV")
    removed = sorted(names - AMBIENT_UNIFFI_EXPORTS)
    for path, text in sources.items():
        changes[path] = exported.sub(lambda m: m.group(0) if m.group(2) in AMBIENT_UNIFFI_EXPORTS
                                     else "// " + UNEXPORTED_MARKER + ".\n" + m.group(1), text)

    # Every unexported function, including those unexported by an earlier run.
    unexported = set(removed) | set(re.findall(
        r"// " + re.escape(UNEXPORTED_MARKER) + r"\.\n(?:#\[allow\([a-z_:, ]+\)\]\n)*pub (?:async )?fn ([a-z0-9_]+)\(",
        "\n".join(changes[path] for path in sources)))
    gone = {kotlin_camel(name) for name in unexported}
    kotlin = root / uniffi_facade
    facade = changes.get(kotlin, kotlin.read_text(encoding="utf-8"))
    contract_path = root / uniffi_interface
    interface = changes.get(contract_path, contract_path.read_text(encoding="utf-8"))

    aliases = dict((alias, target) for target, alias in re.findall(
        r"(?m)^import uniffi\.monogram_mtproto\.([A-Za-z0-9_]+) as ([A-Za-z0-9_]+)$", facade))
    dead_calls = [re.escape("uniffi.monogram_mtproto." + name) for name in gone]
    dead_calls += [r"(?<![.\w])" + re.escape(alias) for alias, target in aliases.items() if target in gone]
    dead_call = re.compile(r"(?:" + "|".join(dead_calls) + r")\(") if dead_calls else None

    contracts = kotlin_members(interface, r"(?:suspend )?")
    overrides = kotlin_members(facade, "override ")
    stubbed = []
    for name, (start, params_end, header_end, end) in sorted(overrides.items(), key=lambda item: -item[1][0]):
        body = facade[start:end]
        if dead_call is None or not dead_call.search(body):
            continue
        if name in AMBIENT_FACADE_METHODS:
            raise SystemExit(f"Ambient TV calls MtprotoNative.{name}, which needs an unexported function")
        if name not in contracts:
            raise SystemExit(f"MtprotoNative.{name} has no interface declaration")
        c_start, c_params_end, c_header_end, _ = contracts[name]
        returns = interface[c_params_end:c_header_end].strip()
        returns = returns.removeprefix(":").strip() or "Unit"
        header = facade[start:params_end]
        stub = (f"{header}: {returns} =\n"
                f'        throw UnsupportedOperationException("{UNEXPORTED_MARKER}: {name}")')
        facade = facade[:start] + stub + facade[end:]
        stubbed.append((name, returns))
    # Stub return types name interface types the facade previously only inferred.
    available = {simple: line for line, simple in re.findall(r"(?m)^(import [\w.]+\.(\w+))$", interface)}
    imported = set(re.findall(r"(?m)^import [\w.]+\.(\w+)$", facade))
    needed = sorted({token for _, returns in stubbed
                     for token in re.findall(r"(?<![\w.])([A-Z]\w*)", returns)
                     if token in available and token not in imported})
    if needed:
        first = re.search(r"(?m)^import ", facade).start()
        facade = facade[:first] + "".join(available[n] + "\n" for n in needed) + facade[first:]
    # Drop imports of unexported functions; a still-used one would fail compilation anyway.
    facade = re.sub(r"(?m)^import uniffi\.monogram_mtproto\.([A-Za-z0-9_]+)(?: as [A-Za-z0-9_]+)?\n",
                    lambda m: "" if m.group(1) in gone else m.group(0), facade)
    if dead_call is not None and dead_call.search(facade):
        raise SystemExit("Monogram facade still calls an unexported UniFFI function")
    changes[kotlin] = facade

    # No other upstream Kotlin source may reach an unexported function.
    sources = root / "native/mtproto/src/main/java/org/monogram/mtproto"
    for other in sorted(sources.glob("*.kt")):
        if other == kotlin:
            continue
        text = changes.get(other, other.read_text(encoding="utf-8"))
        for name in sorted(gone):
            if re.search(r"uniffi\.monogram_mtproto\." + re.escape(name) + r"\b", text):
                raise SystemExit(f"{other.name} calls unexported UniFFI function {name}")
    print(f"Unexported {len(unexported)} unused UniFFI functions; {len(stubbed)} facade methods now throw")


stop_on_mismatch()
trim_uniffi_exports()

uniffi_dto = "native/mtproto-rs/src/dto.rs"
uniffi_stub = "native/mtproto/src/main/java/org/monogram/mtproto/MtprotoNativeStub.kt"


def drop_kotlin_members(source: str, prefix: str, names: set) -> tuple:
    """Remove the named 4-space members with their annotations, comments and one blank line."""
    members = kotlin_members(source, prefix)
    dropped = set()
    for name, (start, _, _, end) in sorted(members.items(), key=lambda item: -item[1][0]):
        if name not in names:
            continue
        lines_before = source[:start].split("\n")[:-1]
        cut = start
        while lines_before and re.match(r"    (@|/\*\*| \*|//)", lines_before[-1]):
            cut -= len(lines_before.pop()) + 1
        if lines_before and not lines_before[-1].strip():
            cut -= len(lines_before.pop()) + 1
        if source[end:end + 1] == "\n":
            end += 1
        source = source[:cut] + source[end:]
        dropped.add(name)
    return source, dropped


def trim_unused_dtos() -> None:
    """Drop UniFFI declarations of DTOs that no kept export reaches, and facade members naming them.

    The Rust types stay (unexported functions still use them); only their FFI converters,
    metadata and generated Kotlin classes go. Kotlin keeps every uniffi.* class under R8."""
    ffi_path, dto_path = root / ffi, root / uniffi_dto
    ffi_source = changes.get(ffi_path, ffi_path.read_text(encoding="utf-8"))
    dto_source = changes.get(dto_path, dto_path.read_text(encoding="utf-8"))
    declaration = re.compile(r"#\[uniffi::remote\((Record|Enum)\)\]\npub (?:struct|enum) (\w+)\b")
    blocks = {}
    for match in declaration.finditer(dto_source):
        blocks[match.group(2)] = (match.start(), rust_block_end(dto_source, match.end()))
    if len(blocks) != dto_source.count("#[uniffi::remote("):
        raise SystemExit("Unexpected UniFFI remote declaration form in " + uniffi_dto)
    # Types named by kept exports, then everything their fields reach.
    roots = set()
    for match in re.finditer(r"#\[uniffi::export\]\n(?:#\[allow\([a-z_:, ]+\)\]\n)*pub (?:async )?fn \w+\(", ffi_source):
        close = kotlin_scan(ffi_source, match.end(), lambda i: ffi_source[i] == ")")
        roots |= set(re.findall(r"\b[A-Z]\w*", ffi_source[match.start():ffi_source.index("{", close)]))
    reached, pending = set(), [name for name in roots if name in blocks]
    while pending:
        name = pending.pop()
        if name in reached:
            continue
        reached.add(name)
        start, end = blocks[name]
        pending += [t for t in re.findall(r"\b[A-Z]\w*", dto_source[start:end]) if t in blocks and t not in reached]
    unused = set(blocks) - reached
    for name in sorted(unused, key=lambda n: -blocks[n][0]):
        start, end = blocks[name]
        dto_source = dto_source[:start] + f"// {UNEXPORTED_MARKER}: no UniFFI declaration for {name}." + dto_source[end:]
    changes[dto_path] = dto_source
    # A callback interface no kept export accepts is not exported either.
    callback = re.compile(r"#\[uniffi::export\(callback_interface\)\]\n(pub trait (\w+))")
    ffi_source = callback.sub(lambda m: m.group(0) if m.group(2) in roots
                              else f"// {UNEXPORTED_MARKER}.\n" + m.group(1), ffi_source)
    changes[ffi_path] = ffi_source

    # Previously removed declarations count as unused on a repeated run.
    unused |= set(re.findall(re.escape(UNEXPORTED_MARKER) + r": no UniFFI declaration for (\w+)\.", dto_source))
    names = re.compile(r"\b(?:" + "|".join(sorted(unused)) + r")\b") if unused else None
    if names is None:
        return
    contract_path, facade_path, stub_path = root / uniffi_interface, root / uniffi_facade, root / uniffi_stub
    contract = changes.get(contract_path, contract_path.read_text(encoding="utf-8"))
    doomed = {name for name, (start, _, _, end) in kotlin_members(contract, r"(?:suspend )?").items()
              if names.search(contract[start:end])}
    needed = doomed & (AMBIENT_FACADE_METHODS | {"libraryVersion"})
    if needed:
        raise SystemExit(f"Ambient TV needs MtprotoNative members {sorted(needed)} with unexported DTOs")
    removed = 0
    for path, prefix in ((contract_path, r"(?:suspend )?"), (facade_path, "override "), (stub_path, "override ")):
        text = changes.get(path, path.read_text(encoding="utf-8"))
        text, dropped = drop_kotlin_members(text, prefix, doomed)
        text = re.sub(r"(?m)^import uniffi\.monogram_mtproto\.(\w+)\n",
                      lambda m: "" if m.group(1) in unused else m.group(0), text)
        if path == contract_path:
            removed = len(dropped)
        changes[path] = text
    sources = root / "native/mtproto/src/main/java/org/monogram/mtproto"
    for other in sorted(sources.glob("*.kt")):
        text = changes.get(other, other.read_text(encoding="utf-8"))
        code = "\n".join(line for line in text.split("\n") if not line.lstrip().startswith(("//", "*", "/*")))
        if names.search(code):
            raise SystemExit(f"{other.name} still names a DTO without UniFFI declaration")
    print(f"Dropped UniFFI declarations of {len(unused)} unused DTOs; {removed} facade members removed")


trim_unused_dtos()

# Commit files only after every source contract has been checked.
for path, result in changes.items():
    current = path.read_text(encoding="utf-8")
    # Every recorded file is patched (a fresh change or one made by an earlier run).
    if NOTICE_MARKER not in result:
        result = modification_notice(path.relative_to(root).as_posix()) + result
    if current != result:
        path.write_text(result, encoding="utf-8")
for relative in unused_wrappers:
    (root / relative).unlink(missing_ok=True)
print("Applied pinned Monogram media-only and native performance patches")
