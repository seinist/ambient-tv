//! Optional pipelined front end for the host (I420) path, adapter option `seamless=2`.
//!
//! The synchronous engine analyses and synthesizes on the caller's thread, which for mpv is
//! the player's own loop: every slow picture delays everything else and there is no reserve.
//! Here one worker thread owns the engine. The adapter only copies a source picture in and a
//! finished picture out; a small bounded queue of finished pictures absorbs jitter after a
//! start or seek. Output is the same pictures with the same timestamps as the synchronous
//! engine produces for the same input (see the tests).
//!
//! Ordering and lifetime rules:
//! * Every command and every output carries a generation. `reset` bumps it; anything older is
//!   dropped on both sides, so a seek never presents a picture from before it.
//! * The worker never blocks indefinitely on a full output queue: it polls and gives up as
//!   soon as the generation changes or the pipeline stops. Commands are unbounded so `reset`
//!   and drop never block the adapter; input depth is bounded by a counter instead.
//! * A timestamp gap ends the old timeline (its remaining pictures are still delivered),
//!   then the picture that caused it starts a new one. Repeated gaps (variable frame rate)
//!   put the engine into bypass rather than restarting forever.
use super::{AmbientSvp, Stats};
use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex};

/// Source pictures handed over but not yet consumed by the worker.
const INPUT_DEPTH: usize = 3;
/// Finished pictures kept ready: at most this many and at most this many bytes.
const OUTPUT_MAX: usize = 8;
const OUTPUT_BYTES: usize = 64 * 1024 * 1024;
/// More gaps than this without `GAP_CLEAN` clean inputs in between: bypass (engine reason 3).
const GAP_LIMIT: u32 = 3;
const GAP_CLEAN: u32 = 250;

pub type Wake = unsafe extern "C" fn(*mut c_void);
struct Waker(Option<Wake>, *mut c_void);
// The adapter guarantees the context outlives the pipeline and that the callback is
// thread-safe (mpv: mp_filter_wakeup).
unsafe impl Send for Waker {}
impl Waker {
    fn wake(&self) {
        if let Some(wake) = self.0 { unsafe { wake(self.1) } }
    }
}

enum Command {
    Frame { generation: u64, pts: i64, data: Vec<u8> },
    /// Decoder motion vectors of the picture with `pts` (codec vectors); sent before it.
    #[cfg(feature = "vulkan")]
    Hints { pts: i64, hints: Vec<crate::codec_vectors::Hint> },
    Drain { generation: u64 },
    Reset,
    Bypass(u32),
}

enum Output {
    Frame { pts: i64, data: Vec<u8>, bypass: bool },
    Drained,
    Failed,
}

struct Shared {
    generation: AtomicU64,
    stop: AtomicBool,
    pending: AtomicUsize,
    stats: Mutex<(Stats, bool)>,
}

pub struct Pipelined {
    commands: mpsc::Sender<Command>,
    outputs: mpsc::Receiver<(u64, Output)>,
    spare_outputs: mpsc::Sender<Vec<u8>>,
    spare_inputs: mpsc::Receiver<Vec<u8>>,
    shared: Arc<Shared>,
    worker: Option<std::thread::JoinHandle<()>>,
    frame_len: usize,
    head: Option<Output>,
}

struct Worker {
    engine: AmbientSvp,
    outputs: mpsc::SyncSender<(u64, Output)>,
    spare_outputs: mpsc::Receiver<Vec<u8>>,
    shared: Arc<Shared>,
    waker: Waker,
    failed: bool,
}

impl Worker {
    fn current(&self, generation: u64) -> bool {
        !self.shared.stop.load(Ordering::Acquire) && self.shared.generation.load(Ordering::Acquire) == generation
    }

    /// Delivers in order; false when the generation moved on or the pipeline stopped.
    fn send(&self, generation: u64, output: Output) -> bool {
        let mut item = (generation, output);
        loop {
            if !self.current(generation) { return false; }
            match self.outputs.try_send(item) {
                Ok(()) => { self.waker.wake(); return true; }
                Err(mpsc::TrySendError::Full(back)) => {
                    item = back;
                    std::thread::sleep(std::time::Duration::from_micros(500));
                }
                Err(mpsc::TrySendError::Disconnected(_)) => return false,
            }
        }
    }

    fn fail(&mut self, generation: u64) {
        self.failed = true;
        self.send(generation, Output::Failed);
    }

    /// Every picture the engine can produce now (all remaining ones with `eof`).
    fn emit(&mut self, generation: u64, eof: bool) -> bool {
        loop {
            if !self.current(generation) { return true; }
            let mut data = self.spare_outputs.try_recv().unwrap_or_default();
            let result = self.engine.receive_visit(|picture| {
                data.clear();
                data.extend_from_slice(picture);
            }, eof);
            match result {
                Ok(Some(pts)) => {
                    let bypass = self.engine.stats().bypass_reason != 0;
                    if !self.send(generation, Output::Frame { pts, data, bypass }) { return true; }
                }
                Ok(None) => return true,
                Err(_) => return false,
            }
        }
    }

    fn publish(&self) {
        if let Ok(mut stats) = self.shared.stats.lock() {
            *stats = (self.engine.stats(), self.engine.settled());
        }
    }

    fn run(mut self, commands: mpsc::Receiver<Command>, spare_inputs: mpsc::Sender<Vec<u8>>) {
        let (mut gaps, mut clean) = (0u32, 0u32);
        while let Ok(command) = commands.recv() {
            if self.shared.stop.load(Ordering::Acquire) { break; }
            match command {
                Command::Reset => {
                    // A failed pipeline stays failed: the adapter replaces it.
                    if !self.failed && self.engine.reset().is_err() {
                        let generation = self.shared.generation.load(Ordering::Acquire);
                        self.fail(generation);
                    }
                    gaps = 0;
                    clean = 0;
                }
                Command::Bypass(reason) => self.engine.bypass(reason),
                #[cfg(feature = "vulkan")]
                Command::Hints { pts, hints } => self.engine.set_hints(pts, hints),
                Command::Drain { generation } => {
                    if !self.failed && self.current(generation) {
                        if self.emit(generation, true) {
                            self.send(generation, Output::Drained);
                            let _ = self.engine.reset();
                        } else {
                            self.fail(generation);
                        }
                    }
                }
                Command::Frame { generation, pts, data } => {
                    if !self.failed && self.current(generation) {
                        // The process-wide gate also stops a running pipeline (tests drive the engine directly).
                        #[cfg(not(test))]
                        if super::ambient_svp_enabled() == 0 { self.engine.bypass(2); }
                        let mut pushed = self.engine.push(&data, pts);
                        if pushed == Err(-3) {
                            // Finish the old timeline, then this picture starts the new one.
                            let flushed = self.emit(generation, true);
                            gaps += 1;
                            clean = 0;
                            pushed = if flushed && self.engine.reset().is_ok() {
                                if gaps > GAP_LIMIT { self.engine.bypass(3); }
                                self.engine.push(&data, pts)
                            } else {
                                Err(-1)
                            };
                        } else if pushed.is_ok() && gaps > 0 {
                            clean += 1;
                            if clean >= GAP_CLEAN { gaps = 0; }
                        }
                        if pushed.is_err() || !self.emit(generation, false) { self.fail(generation); }
                    }
                    self.shared.pending.fetch_sub(1, Ordering::AcqRel);
                    let _ = spare_inputs.send(data);
                }
            }
            self.publish();
            // Input room, a result or new statistics: let the adapter look again.
            self.waker.wake();
        }
    }
}

impl Pipelined {
    pub fn new(engine: AmbientSvp, wake: Option<Wake>, context: *mut c_void) -> Result<Self, AmbientSvp> {
        let frame_len = engine.frame_len();
        let depth = (OUTPUT_BYTES / frame_len.max(1)).clamp(2, OUTPUT_MAX);
        let (commands, command_rx) = mpsc::channel();
        let (output_tx, outputs) = mpsc::sync_channel(depth);
        let (spare_outputs, spare_output_rx) = mpsc::channel();
        let (spare_input_tx, spare_inputs) = mpsc::channel();
        let shared = Arc::new(Shared {
            generation: AtomicU64::new(0),
            stop: AtomicBool::new(false),
            pending: AtomicUsize::new(0),
            stats: Mutex::new((engine.stats(), false)),
        });
        // The engine travels in a slot so a failed spawn hands it back unharmed.
        let slot = Arc::new(Mutex::new(Some(engine)));
        let (worker_slot, worker_shared, waker) = (slot.clone(), shared.clone(), Waker(wake, context));
        let spawned = std::thread::Builder::new().name("svp-pipeline".into()).spawn(move || {
            let Some(engine) = worker_slot.lock().ok().and_then(|mut slot| slot.take()) else { return; };
            let worker = Worker {
                engine, outputs: output_tx, spare_outputs: spare_output_rx,
                shared: worker_shared, waker, failed: false,
            };
            // A panic must not unwind into nothing silently: the adapter sees the
            // disconnected queue as a failure and falls back.
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(move || worker.run(command_rx, spare_input_tx)));
        });
        match spawned {
            Ok(worker) => Ok(Self {
                commands, outputs, spare_outputs, spare_inputs, shared,
                worker: Some(worker), frame_len, head: None,
            }),
            Err(_) => match slot.lock().ok().and_then(|mut slot| slot.take()) {
                Some(engine) => Err(engine),
                None => unreachable!("the engine leaves its slot only on the worker thread"),
            },
        }
    }

    fn generation(&self) -> u64 {
        self.shared.generation.load(Ordering::Acquire)
    }

    /// Whether another source picture can be handed over now.
    pub fn room(&self) -> bool {
        self.shared.pending.load(Ordering::Acquire) < INPUT_DEPTH
    }

    /// 0 accepted, -2 no room yet, -1 the writer failed or the worker is gone.
    pub fn push_filled(&mut self, pts: i64, fill: impl FnOnce(&mut [u8]) -> bool) -> i32 {
        if !self.room() { return -2; }
        let mut data = self.spare_inputs.try_recv().unwrap_or_default();
        data.resize(self.frame_len, 0);
        if !fill(&mut data) { return -1; }
        self.shared.pending.fetch_add(1, Ordering::AcqRel);
        if self.commands.send(Command::Frame { generation: self.generation(), pts, data }).is_err() {
            self.shared.pending.fetch_sub(1, Ordering::AcqRel);
            return -1;
        }
        0
    }

    /// Decoder motion vectors for the next picture with `pts`; ignored by any other picture.
    #[cfg(feature = "vulkan")]
    pub fn push_hints(&mut self, pts: i64, hints: Vec<crate::codec_vectors::Hint>) -> bool {
        self.commands.send(Command::Hints { pts, hints }).is_ok()
    }

    /// What is next without consuming it: 1 a picture, 2 the drain marker, 0 nothing yet,
    /// -1 the pipeline failed.
    pub fn peek(&mut self) -> i32 {
        while self.head.is_none() {
            match self.outputs.try_recv() {
                Ok((generation, output)) => {
                    if generation == self.generation() {
                        self.head = Some(output);
                    } else if let Output::Frame { data, .. } = output {
                        let _ = self.spare_outputs.send(data);
                    }
                }
                Err(mpsc::TryRecvError::Empty) => return 0,
                Err(mpsc::TryRecvError::Disconnected) => return -1,
            }
        }
        match self.head {
            Some(Output::Frame { .. }) => 1,
            Some(Output::Drained) => 2,
            _ => -1,
        }
    }

    /// The timestamp of the next finished picture, without consuming it (seamless=3 warm-up:
    /// pictures already presented as originals are dropped, the next one is kept).
    pub fn peek_pts(&mut self) -> Option<i64> {
        if self.peek() != 1 { return None; }
        match &self.head {
            Some(Output::Frame { pts, .. }) => Some(*pts),
            _ => None,
        }
    }

    /// Consumes what `peek` reported. A picture is visited once; returns (pts, bypass).
    pub fn take(&mut self, visit: impl FnOnce(&[u8])) -> Option<(i64, bool)> {
        match self.head.take() {
            Some(Output::Frame { pts, data, bypass }) => {
                visit(&data);
                let _ = self.spare_outputs.send(data);
                Some((pts, bypass))
            }
            Some(Output::Failed) => { self.head = Some(Output::Failed); None }
            _ => None,
        }
    }

    /// End of stream: the remaining pictures follow, then the drain marker.
    pub fn drain(&mut self) -> bool {
        self.commands.send(Command::Drain { generation: self.generation() }).is_ok()
    }

    /// Seek: nothing produced before this call is delivered after it.
    pub fn reset(&mut self) -> bool {
        self.shared.generation.fetch_add(1, Ordering::AcqRel);
        if matches!(self.head, Some(Output::Failed)) { return false; }
        if let Some(Output::Frame { data, .. }) = self.head.take() {
            let _ = self.spare_outputs.send(data);
        }
        loop {
            match self.outputs.try_recv() {
                Ok((_, Output::Frame { data, .. })) => { let _ = self.spare_outputs.send(data); }
                Ok((_, Output::Failed)) => return false,
                Ok(_) => (),
                Err(mpsc::TryRecvError::Empty) => break,
                Err(mpsc::TryRecvError::Disconnected) => return false,
            }
        }
        self.commands.send(Command::Reset).is_ok()
    }

    pub fn bypass(&mut self, reason: u32) {
        let _ = self.commands.send(Command::Bypass(reason));
    }

    /// The worker's last published statistics and settled state.
    pub fn stats(&self) -> (Stats, bool) {
        self.shared.stats.lock().map(|stats| *stats).unwrap_or_default()
    }
}

impl Drop for Pipelined {
    fn drop(&mut self) {
        self.shared.stop.store(true, Ordering::Release);
        // Disconnect the command queue so a waiting worker returns.
        let (closed, _) = mpsc::channel();
        drop(std::mem::replace(&mut self.commands, closed));
        if let Some(worker) = self.worker.take() { let _ = worker.join(); }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Config, AMBIENTSVP_ABI};

    fn config(target: u32) -> Config {
        Config {
            abi: AMBIENTSVP_ABI, width: 96, height: 66,
            source_num: 24, source_den: 1, target_num: target, target_den: 1,
            preset: 1, backend: 1, threads: 1, artifacts: 0, scene: 0,
            algo: 13, block: 16, overlap: 1, pel: 1, search: 1,
        }
    }

    fn picture(c: &Config, n: u32) -> Vec<u8> {
        let (w, h) = (c.width, c.height);
        let mut raw = vec![128u8; (w * h * 3 / 2) as usize];
        for y in 0..h { for x in 0..w { raw[(y * w + x) as usize] = (((x + n * 2) * 7 + y * 3) % 251) as u8; } }
        raw
    }

    fn pts(n: u32) -> i64 { 5_000_000 + i64::from(n) * 1_000_000 / 24 }

    fn serial(c: &Config, frames: std::ops::Range<u32>) -> Vec<(i64, Vec<u8>)> {
        let mut engine = AmbientSvp::new(*c).unwrap();
        let mut out = vec![0; engine.frame_len()];
        let mut all = Vec::new();
        for n in frames {
            engine.push(&picture(c, n), pts(n)).unwrap();
            while let Some(p) = engine.receive(&mut out, false).unwrap() { all.push((p, out.clone())); }
        }
        while let Some(p) = engine.receive(&mut out, true).unwrap() { all.push((p, out.clone())); }
        all
    }

    /// Feeds like the adapter: push while there is room, take whatever is ready.
    fn pump(pipe: &mut Pipelined, c: &Config, frames: std::ops::Range<u32>, all: &mut Vec<(i64, Vec<u8>)>) {
        for n in frames {
            let source = picture(c, n);
            let deadline = std::time::Instant::now() + std::time::Duration::from_secs(20);
            loop {
                collect(pipe, all);
                match pipe.push_filled(pts(n), |dst| { dst.copy_from_slice(&source); true }) {
                    0 => break,
                    -2 => std::thread::sleep(std::time::Duration::from_millis(1)),
                    code => panic!("push failed {code}"),
                }
                assert!(std::time::Instant::now() < deadline, "pipeline stalled");
            }
        }
    }

    fn collect(pipe: &mut Pipelined, all: &mut Vec<(i64, Vec<u8>)>) -> bool {
        loop {
            match pipe.peek() {
                1 => {
                    let mut copy = Vec::new();
                    let (p, bypass) = pipe.take(|data| copy.extend_from_slice(data)).unwrap();
                    assert!(!bypass);
                    all.push((p, copy));
                }
                2 => { assert!(pipe.take(|_| ()).is_none()); return true; }
                0 => return false,
                code => panic!("pipeline failed {code}"),
            }
        }
    }

    fn finish(pipe: &mut Pipelined, all: &mut Vec<(i64, Vec<u8>)>) {
        assert!(pipe.drain());
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(20);
        while !collect(pipe, all) {
            assert!(std::time::Instant::now() < deadline, "drain never completed");
            std::thread::sleep(std::time::Duration::from_millis(1));
        }
    }

    #[test]
    fn pipelined_output_equals_the_synchronous_engine() {
        for target in [48, 60] {
            let c = config(target);
            let expected = serial(&c, 0..24);
            let mut pipe = Pipelined::new(AmbientSvp::new(c).unwrap(), None, std::ptr::null_mut()).ok().unwrap();
            let mut actual = Vec::new();
            pump(&mut pipe, &c, 0..24, &mut actual);
            finish(&mut pipe, &mut actual);
            assert_eq!(expected.len(), actual.len());
            assert!(expected.len() > 24, "no interpolation happened");
            for (index, (a, b)) in expected.iter().zip(&actual).enumerate() {
                assert_eq!(a.0, b.0, "timestamp {index}");
                assert!(a.1 == b.1, "picture {index} differs");
            }
            let (stats, _) = pipe.stats();
            assert_eq!(stats.input_frames, 24);
        }
    }

    #[test]
    fn reset_never_delivers_a_picture_from_before_it() {
        let c = config(60);
        let mut pipe = Pipelined::new(AmbientSvp::new(c).unwrap(), None, std::ptr::null_mut()).ok().unwrap();
        let mut before = Vec::new();
        pump(&mut pipe, &c, 0..12, &mut before);
        assert!(pipe.reset());
        // The new timeline starts later; everything delivered now must belong to it.
        let mut after = Vec::new();
        pump(&mut pipe, &c, 100..112, &mut after);
        finish(&mut pipe, &mut after);
        assert!(!after.is_empty());
        assert!(after.iter().all(|(p, _)| *p >= pts(100)), "stale picture after reset");
        let expected = serial(&c, 100..112);
        assert_eq!(expected.iter().map(|e| e.0).collect::<Vec<_>>(), after.iter().map(|e| e.0).collect::<Vec<_>>());
        // The drain marker leaves the pipeline usable for another timeline (replay after EOF).
        let mut again = Vec::new();
        pump(&mut pipe, &c, 200..206, &mut again);
        finish(&mut pipe, &mut again);
        assert!(again.iter().all(|(p, _)| *p >= pts(200)));
    }

    #[test]
    fn a_gap_finishes_the_old_timeline_and_starts_a_new_one() {
        let c = config(48);
        let mut pipe = Pipelined::new(AmbientSvp::new(c).unwrap(), None, std::ptr::null_mut()).ok().unwrap();
        let mut all = Vec::new();
        pump(&mut pipe, &c, 0..8, &mut all);
        pump(&mut pipe, &c, 40..48, &mut all);
        finish(&mut pipe, &mut all);
        let mut expected = serial(&c, 0..8);
        expected.extend(serial(&c, 40..48));
        assert_eq!(expected.iter().map(|e| e.0).collect::<Vec<_>>(), all.iter().map(|e| e.0).collect::<Vec<_>>());
        assert!(all.windows(2).all(|pair| pair[0].0 < pair[1].0), "timestamps went backwards");
    }

    /// seamless=3 warm-up: pictures up to the last presented original are skipped by looking at
    /// their timestamp first; what follows is exactly the synchronous engine's output from there.
    #[test]
    fn warm_up_skips_by_timestamp_and_continues_seamlessly() {
        let c = config(60);
        let expected = serial(&c, 0..30);
        let mut pipe = Pipelined::new(AmbientSvp::new(c).unwrap(), None, std::ptr::null_mut()).ok().unwrap();
        let through = pts(11);
        let mut kept: Vec<(i64, Vec<u8>)> = Vec::new();
        for n in 0..30u32 {
            let source = picture(&c, n);
            let deadline = std::time::Instant::now() + std::time::Duration::from_secs(20);
            loop {
                // Drop what was already shown as an original; keep everything after it.
                while let Some(next) = pipe.peek_pts() {
                    if next <= through {
                        let (taken, _) = pipe.take(|_| ()).unwrap();
                        assert_eq!(taken, next, "peek_pts must name the picture take consumes");
                    } else {
                        let mut copy = Vec::new();
                        let (taken, _) = pipe.take(|data| copy.extend_from_slice(data)).unwrap();
                        assert_eq!(taken, next);
                        kept.push((taken, copy));
                    }
                }
                match pipe.push_filled(pts(n), |dst| { dst.copy_from_slice(&source); true }) {
                    0 => break,
                    -2 => std::thread::sleep(std::time::Duration::from_millis(1)),
                    code => panic!("push failed {code}"),
                }
                assert!(std::time::Instant::now() < deadline, "pipeline stalled");
            }
        }
        finish(&mut pipe, &mut kept);
        let after: Vec<_> = expected.into_iter().filter(|(p, _)| *p > through).collect();
        assert!(!after.is_empty());
        assert_eq!(kept.len(), after.len());
        for ((a, x), (b, y)) in kept.iter().zip(after.iter()) {
            assert_eq!(a, b);
            assert!(x == y, "picture at {a} differs");
        }
        // Nothing queued: peek_pts reports no picture and leaves the pipeline usable.
        assert_eq!(pipe.peek_pts(), None);
    }

    #[test]
    fn dropping_with_a_full_output_queue_does_not_hang() {
        let c = config(60);
        let mut pipe = Pipelined::new(AmbientSvp::new(c).unwrap(), None, std::ptr::null_mut()).ok().unwrap();
        // Never take output: the worker ends up waiting on the full queue.
        for n in 0..INPUT_DEPTH as u32 {
            let source = picture(&c, n);
            assert_eq!(pipe.push_filled(pts(n), |dst| { dst.copy_from_slice(&source); true }), 0);
        }
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(20);
        while pipe.room() && std::time::Instant::now() < deadline {
            std::thread::sleep(std::time::Duration::from_millis(1));
        }
        for n in INPUT_DEPTH as u32..40 {
            let source = picture(&c, n);
            let wait = std::time::Instant::now() + std::time::Duration::from_millis(200);
            while pipe.push_filled(pts(n), |dst| { dst.copy_from_slice(&source); true }) == -2
                && std::time::Instant::now() < wait {
                std::thread::sleep(std::time::Duration::from_millis(1));
            }
        }
        drop(pipe);
    }
}
