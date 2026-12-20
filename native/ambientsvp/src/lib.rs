//! Shared Open-SVPFlow engine. No Android, player, VapourSynth or Python runtime.
use std::{
    collections::BTreeMap,
    panic::{AssertUnwindSafe, catch_unwind},
    time::Instant,
};
mod smoother;
mod parallel_analysis;
#[cfg(any(test,target_os="android"))]
mod hardware_buffer;
use smoother::Smoother;
use std::sync::Arc;
use svpflow1_vs::{Analyser, SuperBuilder, SuperFrame};
#[cfg(feature = "vulkan")]
mod gpu;
#[cfg(feature = "vulkan")]
pub mod resident;
#[cfg(feature = "vulkan")]
mod resident_vulkan;
#[cfg(feature = "vulkan")]
mod vulkan_memory;
#[cfg(feature = "vulkan")]
mod vulkan_submit;
#[cfg(all(feature = "vulkan", any(test, target_os = "android")))]
mod vulkan_idle_pool;
#[cfg(all(target_os="android",feature="vulkan"))]
mod mediacodec_reader;
#[cfg(all(feature="vulkan",any(test,target_os="android")))]
mod ahb_timing;
#[cfg(all(target_os="android",feature="vulkan"))]
mod ahb_vulkan;
#[cfg(all(target_os="android",feature="vulkan"))]
mod android_stream;
#[cfg(feature = "vulkan")]
mod pipeline_cache;
pub mod pipelined;
// Experimental reusable exact metric; not a replacement for the upstream analyser.
#[cfg(feature = "vulkan")]
pub mod motion;
#[cfg(feature = "vulkan")]
pub mod motion_select;
#[cfg(feature = "vulkan")]
pub mod motion_packet;
#[cfg(feature = "vulkan")]
mod motion_search;
#[cfg(feature = "vulkan")]
pub mod codec_vectors;
#[cfg(all(test, feature = "vulkan"))]
mod benchmark_quality;

const MAX_QUEUE: usize = 10;
const MAX_FRAMES: i32 = 100_000_000;
const MAX_RECYCLED_FRAME_BYTES: usize = 32 * 1024 * 1024;
const ADAPTIVE_PRESET: u32 = 4;
const MAX_ADAPTIVE_LEVEL: u32 = 2;
/// Source time after an engine starts in which analysis cost is no overload verdict: the
/// first pictures pay for pipeline/shader creation and first uploads (Shield: >100 ms each).
const STARTUP_GRACE_US: u64 = 2_000_000;
/// Even during the start-up grace, a single input this slow means the device cannot run SVP.
const STARTUP_SAFETY_US: u64 = 2_000_000;
/// Consecutive comfortably fast one-second windows before the adaptive preset
/// tries one more expensive analysis level again.
const ADAPTIVE_RECOVERY_WINDOWS: u32 = 10;
/// A window counts as comfortable below 40% of the real-time budget, far from
/// the 85% overload threshold, so a raised level does not immediately fall back.
const ADAPTIVE_RECOVERY_COST_US: u64 = 400_000;
/// A reduction within this many windows after a recovery marks the oscillation:
/// that level stays the most expensive one for the rest of the session.
const ADAPTIVE_RECOVERY_PROBATION: u32 = 10;

// Decoder, audio and render threads must retain CPU time. Small images
// don't amortize dispatch overhead as well as HD images. Explicit settings
// remain authoritative, including on constrained cpusets.
fn worker_count(requested: u32, available: usize, pixels: u64) -> usize {
    if requested != 0 { return requested.clamp(1, 8) as usize; }
    let available = available.max(1);
    let reserved = if available >= 8 { 2 } else { 1 };
    let budget = available.saturating_sub(reserved).max(1);
    let target = if pixels <= 320 * 240 { 2 }
        else if pixels <= 1280 * 720 { 4 }
        else { 6 };
    budget.min(target)
}

#[cfg(test)]
mod worker_tests {
    use super::*;
    #[test]
    fn auto_workers_reserve_cpu_for_playback_and_scale_with_work() {
        assert_eq!(worker_count(0, 1, 1920*1080), 1);
        assert_eq!(worker_count(0, 4, 1920*1080), 3);
        assert_eq!(worker_count(0, 8, 320*180), 2);
        assert_eq!(worker_count(0, 8, 1280*720), 4);
        assert_eq!(worker_count(0, 8, 3840*2160), 6);
        assert_eq!(worker_count(8, 2, 320*180), 8);
    }
}
static ENABLED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
static INTERPOLATED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
// Emitted target-cadence ticks, including intentional copies of static scenes.
static HOST_TARGET_OUTPUTS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
static GPU_FRAMES: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
/// Process-wide count of engines that became settled; players without per-engine access compare it.
static SETTLED: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
#[cfg(all(target_os="android",feature="vulkan"))]
static ANDROID_RESIDENT_OUTPUTS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
#[cfg(all(target_os="android",feature="vulkan"))]
static ANDROID_HDR_OUTPUTS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
#[cfg(all(target_os="android",feature="vulkan"))]
#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_mark_hdr_output(){ANDROID_HDR_OUTPUTS.fetch_add(1,std::sync::atomic::Ordering::Relaxed);}
#[cfg(all(target_os="android",feature="vulkan"))]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_dynamicSceneCapability(_: *mut std::ffi::c_void,_:*mut std::ffi::c_void)->i32{1}
#[cfg(all(target_os="android",feature="vulkan"))]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_hdrResidentOutputs(_: *mut std::ffi::c_void,_:*mut std::ffi::c_void)->i64{
    ANDROID_HDR_OUTPUTS.load(std::sync::atomic::Ordering::Relaxed) as i64
}

/// Must equal AMBIENTSVP_ABI in include/ambientsvp.h and SVP_NATIVE_ABI in SvpNative.kt.
/// The engine, both player adapters and the JNI check are rebuilt together when it changes.
pub const AMBIENTSVP_ABI: u32 = 2;

#[repr(C)]
#[derive(Clone, Copy, Debug)]
pub struct Config {
    pub abi: u32,
    pub width: u32,
    pub height: u32,
    pub source_num: u32,
    pub source_den: u32,
    pub target_num: u32,
    pub target_den: u32,
    pub preset: u32,
    pub backend: u32,
    pub threads: u32,
    pub artifacts: u32,
    pub scene: u32,
    pub algo: u32,
    pub block: u32,
    pub overlap: u32,
    pub pel: u32,
    pub search: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct Stats {
    pub input_frames: u64,
    pub output_frames: u64,
    pub interpolated_frames: u64,
    pub analysis_us: u64,
    pub synthesis_us: u64,
    pub queued_frames: u32,
    pub backend: u32,
    pub bypass_reason: u32,
    pub preset: u32,
}

enum OutputTarget<'a> {
    Slice(&'a mut [u8]),
    Visit(&'a mut dyn FnMut(&[u8])),
}
impl OutputTarget<'_> {
    fn write(&mut self, data: &[u8]) {
        match self {
            Self::Slice(out) => out.copy_from_slice(data),
            Self::Visit(visit) => visit(data),
        }
    }
}

struct Source {
    data: Vec<u8>,
    pts: i64,
}

// Capacity (rather than length) is the amount of retained CPU storage.
// Only owned, retired frame allocations enter the spare pool.
#[derive(Default)]
struct FramePool {
    frames: Vec<Vec<u8>>,
    bytes: usize,
}
impl FramePool {
    fn pop(&mut self) -> Option<Vec<u8>> {
        let frame=self.frames.pop()?;
        self.bytes-=frame.capacity();
        Some(frame)
    }
    fn recycle(&mut self,frame:Vec<u8>) {
        let bytes=frame.capacity();
        if bytes!=0 && self.frames.len()<MAX_QUEUE
            && bytes<=MAX_RECYCLED_FRAME_BYTES-self.bytes {
            self.bytes+=bytes;
            self.frames.push(frame);
        }
    }
}

#[cfg(test)]
#[test]
fn frame_pool_accounts_capacity_on_reuse_and_rejection(){
    let mut pool=FramePool::default();
    for _ in 0..MAX_QUEUE+2 {
        let mut frame=Vec::with_capacity(4096);
        frame.resize(1,0);
        pool.recycle(frame);
    }
    assert_eq!(pool.frames.len(),MAX_QUEUE);
    assert_eq!(pool.bytes,pool.frames.iter().map(Vec::capacity).sum::<usize>());
    let mut frame=pool.pop().unwrap();
    frame.reserve_exact(8192);
    pool.recycle(frame);
    assert_eq!(pool.bytes,pool.frames.iter().map(Vec::capacity).sum::<usize>());
    while pool.pop().is_some(){}
    assert_eq!(pool.bytes,0);
    pool.recycle(Vec::new());
    assert!(pool.frames.is_empty());
    let large=Vec::with_capacity(MAX_RECYCLED_FRAME_BYTES/2+1);
    pool.recycle(large);
    pool.recycle(Vec::with_capacity(MAX_RECYCLED_FRAME_BYTES/2+1));
    assert_eq!(pool.frames.len(),1);
    assert!(pool.bytes<=MAX_RECYCLED_FRAME_BYTES);
    pool.pop().unwrap();
    assert_eq!(pool.bytes,0);
}

pub struct AmbientSvp {
    config: Config,
    builder: SuperBuilder,
    analyser: Analyser,
    analysis_options: String,
    adaptive_level: u32,
    /// Most expensive level the adaptive preset may still return to.
    adaptive_ceiling: u32,
    fast_windows: u32,
    /// Windows since the last recovery; None if none is on probation.
    recovery_probation: Option<u32>,
    smoother: Smoother,
    pool: Arc<rayon::ThreadPool>,
    previous: Option<SuperFrame>,
    /// Motion search on its own thread, one pair ahead of synthesis (`set_parallel`).
    parallel: Option<parallel_analysis::ParallelAnalysis>,
    /// Analysis part of `window_cost_us` in parallel mode, where both stages overlap.
    window_analysis_us: u64,
    /// Decoder motion vectors for the picture with this pts (`set_hints`, codec vectors).
    #[cfg(feature = "vulkan")]
    hints: Option<(i64, Vec<codec_vectors::Hint>)>,
    #[cfg(feature = "vulkan")]
    codec_history: Option<codec_vectors::History>,
    repeated_vectors: Option<Arc<Vec<u8>>>,
    #[cfg(feature = "vulkan")]
    experimental_motion: bool,
    /// The player option "GPU motion search": the parallel passes, and on any failure back to
    /// the CPU analyser while Vulkan synthesis stays (the benchmark path retires the GPU instead).
    #[cfg(feature = "vulkan")]
    gpu_motion: bool,
    #[cfg(feature = "vulkan")]
    experimental_motion_pairs: u64,
    #[cfg(feature = "vulkan")]
    experimental_motion_failures: u64,
    frames: BTreeMap<i32, Source>,
    recycled_frames: FramePool,
    input: i32,
    output: i32,
    origin: Option<i64>,
    eof: bool,
    stats: Stats,
    last_output: Option<i64>,
    window_cost_us: u64,
    window_inputs: u32,
    window_output_base: u64,
    slow_windows: u32,
    slow_inputs: u32,
    /// Temporal history is filled and a full source-second after the first ran on budget
    /// with interpolation. Cleared by reset and bypass; see `ambient_svp_settled`.
    settled: bool,
    options: String,
    needs_neighbors: bool,
    #[cfg(feature = "vulkan")]
    gpu: Option<gpu::Gpu>,
    #[cfg(feature = "vulkan")]
    prefetched: Option<i32>,
    #[cfg(all(test, feature = "vulkan"))]
    disable_prefetch: bool,
}

/// Codec-seeded pairs since process start (adapter metadata "codec-vector-pairs").
static CODEC_VECTOR_PAIRS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// Vectors of the pair (older, newer): from the decoder's motion vectors when `hints` holds
/// usable ones (codec vectors), otherwise the upstream analyser as always.
#[cfg(feature = "vulkan")]
pub(crate) fn analyse_pair(builder: &SuperBuilder, analyser: &Analyser, older: &SuperFrame, newer: &SuperFrame,
                           hints: Option<&[codec_vectors::Hint]>, history: &mut Option<codec_vectors::History>)
                           -> Result<Vec<u8>, String> {
    if let Some(hints) = hints {
        match codec_vectors::analyse(builder, &analyser.vector_header(), older, newer, hints, history) {
            Ok(packet) => {
                CODEC_VECTOR_PAIRS.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                return Ok(packet);
            }
            Err(_) => *history = None,
        }
    }
    analyser.analyse(older, newer)
}
#[cfg(not(feature = "vulkan"))]
pub(crate) fn analyse_pair(_: &SuperBuilder, analyser: &Analyser, older: &SuperFrame, newer: &SuperFrame,
                           _: Option<&[u8]>, _: &mut ()) -> Result<Vec<u8>, String> {
    analyser.analyse(older, newer)
}

impl AmbientSvp {
    pub fn new(c: Config) -> Result<Self, String> {
        Self::new_inner(c, false)
    }

    fn new_inner(c: Config, background: bool) -> Result<Self, String> {
        if c.abi != AMBIENTSVP_ABI
            || c.width < 32
            || c.height < 32
            || c.width > 3840
            || c.height > 2160
            || c.width % 2 != 0
            || c.height % 2 != 0
            || c.source_num == 0
            || c.source_den == 0
            || c.target_num == 0
            || c.target_den == 0
            || c.preset > ADAPTIVE_PRESET
            || c.backend > 2
            || c.threads > 8 || c.artifacts > 3 || !scene_field_valid(c.scene)
            || !matches!(c.algo, 0 | 13 | 21 | 23)
            || !matches!(c.block, 0 | 8 | 16 | 32)
            || c.overlap > 4 || !matches!(c.pel, 0 | 1 | 2 | 4) || c.search > 3
            || [c.source_num, c.source_den, c.target_num, c.target_den]
                .iter()
                .any(|n| *n > 1_000_000)
        {
            return Err("unsupported configuration".into());
        }
        let src = c.source_num as f64 / c.source_den as f64;
        let dst = c.target_num as f64 / c.target_den as f64;
        if !(5.0..=120.0).contains(&src) || dst <= src || dst > 120.0 || dst / src > 5.0 {
            return Err("unsupported frame rate".into());
        }
        let threads = worker_count(c.threads,
            std::thread::available_parallelism().map_or(2, |n| n.get()),
            u64::from(c.width) * u64::from(c.height));
        let pool = rayon::ThreadPoolBuilder::new()
            .num_threads(threads)
            .thread_name(|index| format!("svp-worker-{index}"))
            .build()
            .map(Arc::new)
            .map_err(|e| e.to_string())?;
        // The persistent analysis pool must retain its normal priority.
        // Lower only the disposable preparation thread, after spawning it.
        #[cfg(target_os = "android")]
        if background {
            unsafe { libc::setpriority(libc::PRIO_PROCESS, 0, 5); }
        }
        #[cfg(not(target_os = "android"))]
        let _ = background;
        // Start automatic mode conservatively. No architecture-wide AVX/NEON requirement.
        let preset = if c.preset == 0 || c.preset == ADAPTIVE_PRESET { 1 } else { c.preset };
        let pel = if c.pel != 0 { c.pel } else if preset == 3 { 2 } else { 1 };
        let builder = SuperBuilder::new(c.width as i32, c.height as i32, pel as i32)?;
        let block = if c.block != 0 { c.block } else if preset == 1 { 32 } else { 16 };
        let overlap = if c.overlap != 0 { c.overlap - 1 } else if preset == 1 { 0 } else { 2 };
        // Keep every configuration CPU-compatible, including a later Vulkan fallback.
        let overlap = if block == 8 && overlap == 1 { 2 } else { overlap };
        let search = match c.search {
            1 => ",main:{search:{type:4,distance:1,coarse:{distance:1,trymany:false}}}",
            2 => ",main:{search:{type:4,distance:2,coarse:{distance:2,trymany:false}}}",
            3 => ",main:{search:{type:4,distance:4,coarse:{distance:4,trymany:true}}}",
            _ => "",
        };
        // No changes to the old presets or explicit tuning. Only the new
        // opt-in adaptive preset may switch upstream fast analysis levels.
        let analysis_options = format!("{{block:{{w:{block},h:{block},overlap:{overlap}}},vectors:3{search}");
        let analyser = Analyser::with_options(&builder, &format!("{analysis_options},fast:0}}"))?;
        let algo = if c.algo != 0 { c.algo } else if preset == 3 { 23 } else { 13 };
        // Keep zero=0: perfect motion matches must not be mistaken for scene cuts.
        let blocks = match c.scene & SCENE_SENSITIVITY_MASK { 1 => 30, 3 => 70, _ => 50 };
        let (scene_mode, scene_blend) = scene_frame_mode(&c);
        // SAD masks work for both the pairwise and coverage algorithms.
        // Keep coverage enabled: cover=0 silently changes upstream algorithms 21/23 to 11.
        let mask = match c.artifacts {
            1 => ",mask:{cover:100,area:0}",
            2 => ",mask:{cover:100,area:50,area_sharp:1,area_blend:0.4}",
            3 => ",mask:{cover:100,area:100,area_sharp:1,area_blend:0.7}",
            _ => "",
        };
        let options = format!(
            "{{rate:{{abs:true,num:{},den:{}}},algo:{algo},scene:{{mode:{scene_mode},limits:{{zero:0,blocks:{blocks}}}{}}},gpu:false{mask}}}",
            c.target_num, c.target_den, if scene_blend { ",blend:true" } else { "" },
        );
        let smoother = Smoother::new(
            c.width as i32,
            c.height as i32,
            c.source_num as i32,
            c.source_den as i32,
            MAX_FRAMES,
            &options,
            &analyser.vector_header(),
        )?;
        #[cfg(feature = "vulkan")]
        let gpu = if c.backend != 1 {
            gpu::Gpu::new(c.width, c.height).ok()
        } else {
            None
        };
        #[cfg(feature = "vulkan")]
        let backend = if gpu.is_some() { 2 } else { 1 };
        #[cfg(not(feature = "vulkan"))]
        let backend = 1;
        // An explicitly requested but unavailable Vulkan device falls back to CPU synthesis,
        // like automatic selection; stats.backend reports what actually runs.
        Ok(Self {
            config: c,
            builder,
            analyser,
            analysis_options,
            adaptive_level: 0,
            adaptive_ceiling: 0,
            fast_windows: 0,
            recovery_probation: None,
            smoother,
            pool,
            previous: None,
            parallel: None,
            window_analysis_us: 0,
            #[cfg(feature = "vulkan")]
            hints: None,
            #[cfg(feature = "vulkan")]
            codec_history: None,
            repeated_vectors: None,
            #[cfg(feature = "vulkan")]
            experimental_motion: false,
            #[cfg(feature = "vulkan")]
            gpu_motion: false,
            #[cfg(feature = "vulkan")]
            experimental_motion_pairs: 0,
            #[cfg(feature = "vulkan")]
            experimental_motion_failures: 0,
            frames: BTreeMap::new(),
            recycled_frames: FramePool::default(),
            input: 0,
            output: 0,
            origin: None,
            eof: false,
            stats: Stats {
                backend,
                preset: if c.preset == ADAPTIVE_PRESET { ADAPTIVE_PRESET } else { preset },
                ..Stats::default()
            },
            last_output: None,
            window_cost_us: 0,
            window_inputs: 0,
            window_output_base: 0,
            slow_windows: 0,
            slow_inputs: 0,
            settled: false,
            options,
            needs_neighbors: algo == 23,
            #[cfg(feature = "vulkan")]
            gpu,
            #[cfg(feature = "vulkan")]
            prefetched: None,
            #[cfg(all(test, feature = "vulkan"))]
            disable_prefetch: false,
        })
    }

    // Compile representative initial synthesis variants with a small independent
    // fixture. Pipeline keys depend on quality flags, not video dimensions.
    // The real engine starts with empty temporal history.
    #[cfg(all(feature = "vulkan", any(test, target_os = "android")))]
    fn warm_initial_pipelines(&mut self) {
        use svpflow_core::smooth_engine::Output;
        if self.gpu.is_none() { return; }
        let config = Config { width:128, height:96, backend:1, threads:1, ..self.config };
        let Ok(mut fixture) = Self::new(config) else { return; };
        let (w,h) = (config.width as usize,config.height as usize);
        let mut previous = None;
        for n in 0..5i32 {
            let mut raw = vec![128; w*h*3/2];
            for y in 0..h {
                for x in 0..w {
                    raw[y*w+x] = if (x+w-n as usize*2)%w < 48 { 180 } else { 64 };
                }
            }
            let Ok(current) = fixture.builder.build(&raw) else { return; };
            if let Some(last) = previous.as_ref() {
                let Ok(vectors) = fixture.pool.install(||fixture.analyser.analyse(last,&current)) else { return; };
                fixture.smoother.set_vectors(n-1,Arc::new(vectors));
            }
            previous=Some(current);
        }
        let gpu = self.gpu.as_mut().unwrap();
        for output in 1..=12 {
            if fixture.required_input(fixture.smoother.plan(output)) >= 5 { break; }
            if let Output::Gpu(job) = fixture.smoother.prepare_gpu(output) {
                if gpu.warm_pipelines(&job).is_err() { break; }
            }
        }
    }

    // Allocate and touch a small number of full-size input buffers while
    // originals are still passing through. No fake frames, timestamps,
    // motion vectors or lifetime counters enter the production history.
    #[cfg(any(test, target_os = "android"))]
    fn prewarm_input_storage(&mut self) {
        const STARTUP_BYTES: usize = 16 * 1024 * 1024;
        let len = self.frame_len();
        let count = (STARTUP_BYTES / len).min(3);
        for _ in 0..count {
            let mut frame = Vec::new();
            if frame.try_reserve_exact(len).is_err() { break; }
            if frame.capacity() > STARTUP_BYTES.saturating_sub(self.recycled_frames.bytes) { break; }
            frame.resize(len,128);
            self.recycle_frame(frame);
        }
    }

    pub fn frame_len(&self) -> usize {
        self.config.width as usize * self.config.height as usize * 3 / 2
    }

    // Cap spare capacity separately from live frames: 4K I420 is about
    // 12 MiB per allocation, so ten spare frames are not appropriate.
    /// Explicit Rust-only benchmark/experimental entry point. This is not
    /// part of the C ABI, cannot be enabled by player settings, and does
    /// not claim identical vectors to the upstream analyser.
    pub fn enable_experimental_motion(&mut self)->Result<(),String>{
        #[cfg(feature="vulkan")]
        {
            if self.input!=0 || self.stats.bypass_reason!=0 || self.gpu.is_none()
                || self.config.preset==ADAPTIVE_PRESET
                || !motion_search::MotionSearch::supported(&self.analyser.vector_header()){
                return Err("unsupported experimental motion session".into());
            }
            self.experimental_motion=true;
            Ok(())
        }
        #[cfg(not(feature="vulkan"))]
        Err("experimental motion requires Vulkan".into())
    }

    pub fn experimental_motion_stats(&self)->(u64,u64){
        #[cfg(feature="vulkan")]
        { (self.experimental_motion_pairs,self.experimental_motion_failures) }
        #[cfg(not(feature="vulkan"))]
        { (0,0) }
    }

    fn recycle_frame(&mut self, data: Vec<u8>) {
        self.recycled_frames.recycle(data);
    }

    pub fn reset(&mut self) -> Result<(), String> {
        self.smoother = Smoother::new(
            self.config.width as i32,
            self.config.height as i32,
            self.config.source_num as i32,
            self.config.source_den as i32,
            MAX_FRAMES,
            &self.options,
            &self.analyser.vector_header(),
        )?;
        for source in std::mem::take(&mut self.frames).into_values() {
            self.recycle_frame(source.data);
        }
        self.previous = None;
        self.repeated_vectors = None;
        if let Some(parallel) = self.parallel.as_mut() { parallel.reset(); }
        #[cfg(feature = "vulkan")]
        { self.codec_history = None; self.hints = None; }
        self.input = 0;
        self.output = 0;
        self.origin = None;
        self.last_output = None;
        self.eof = false;
        // The history is empty again; the warm budget below keeps re-settling short.
        self.settled = false;
        // Readiness must be established by this timeline's output, not by
        // historical novel pictures or by frames queued before a seek.
        self.window_output_base = self.stats.output_frames;
        // A vout flush is a timeline reset, not a new performance session.
        // Retain lifetime counters, the cost budget and any safety bypass so
        // repeated late-frame flushes cannot defeat overload protection.
        self.stats.queued_frames = 0;
        #[cfg(feature = "vulkan")]
        {
            self.prefetched = None;
            if let Some(gpu) = self.gpu.as_mut() { gpu.clear_sources(); }
        }
        Ok(())
    }

    /// Changing search effort does not change block layout, pel, cadence or
    /// timestamps. Future pairs use the cheaper analysis; existing vectors
    /// remain valid only if the upstream vector contract is identical.
    fn reduce_analysis_effort(&mut self) -> bool {
        if self.config.preset != ADAPTIVE_PRESET || self.adaptive_level >= MAX_ADAPTIVE_LEVEL
            || self.stats.bypass_reason != 0 {
            return false;
        }
        let next = self.adaptive_level + 1;
        if !self.set_analysis_level(next) { return false; }
        // Falling back soon after a recovery: never retry the faster-failing level.
        if self.recovery_probation.take().is_some() {
            self.adaptive_ceiling = self.adaptive_ceiling.max(next);
        }
        true
    }

    /// Returns to one more expensive level after a sustained comfortable margin.
    /// The same vector-header contract as a reduction applies.
    fn restore_analysis_effort(&mut self) -> bool {
        if self.config.preset != ADAPTIVE_PRESET || self.adaptive_level == 0
            || self.adaptive_level <= self.adaptive_ceiling || self.stats.bypass_reason != 0 {
            return false;
        }
        let next = self.adaptive_level - 1;
        if !self.set_analysis_level(next) { return false; }
        self.recovery_probation = Some(0);
        true
    }

    fn set_analysis_level(&mut self, level: u32) -> bool {
        let Ok(analyser) = Analyser::with_options(
            &self.builder, &format!("{},fast:{level}}}", self.analysis_options)
        ) else { return false; };
        if analyser.vector_header() != self.analyser.vector_header() { return false; }
        if let Some(parallel) = self.parallel.as_mut() {
            let Ok(copy) = Analyser::with_options(
                &self.builder, &format!("{},fast:{level}}}", self.analysis_options)
            ) else { return false; };
            parallel.set_analyser(copy);
        }
        self.analyser = analyser;
        self.adaptive_level = level;
        self.repeated_vectors = None;
        self.slow_inputs = 0;
        self.slow_windows = 0;
        self.fast_windows = 0;
        self.window_cost_us = 0;
        self.window_inputs = 0;
        true
    }

    pub fn push(&mut self, data: &[u8], pts: i64) -> Result<(), i32> {
        if data.len() != self.frame_len() { return Err(-1); }
        self.push_filled(pts, |dst| {
            dst.copy_from_slice(data);
            Ok(())
        })
    }

    // The adapter can write directly into the engine-owned I420 allocation.
    // Validate capacity/timing before invoking the writer; no source pointer
    // survives the call. A failed writer must not advance the timeline.
    fn push_filled(&mut self, pts: i64, fill: impl FnOnce(&mut [u8]) -> Result<(), i32>) -> Result<(), i32> {
        if self.eof || self.input >= MAX_FRAMES - 16 {
            return Err(-1);
        }
        if self.frames.len() >= MAX_QUEUE {
            return Err(-2);
        }
        if let Some(origin) = self.origin.filter(|_| self.stats.bypass_reason == 0) {
            let expected = origin.checked_add(self.source_time(self.input)).ok_or(-3)?;
            // Reject VFR/discontinuity rather than gradually losing A/V sync.
            if (pts as i128 - expected as i128).abs() > (self.source_time(1) / 4).max(3000) as i128
            {
                return Err(-3);
            }
        }
        let begin = Instant::now();
        // Decoder motion vectors belong to exactly this picture; anything else is stale.
        #[cfg(feature = "vulkan")]
        let hints = self.hints.take().filter(|(at, _)| *at == pts).map(|(_, hints)| hints);
        #[cfg(not(feature = "vulkan"))]
        let hints: Option<Vec<u8>> = None;
        let mut stored = self.recycled_frames.pop().unwrap_or_default();
        stored.resize(self.frame_len(), 0);
        if let Err(e) = fill(&mut stored) {
            self.recycle_frame(stored);
            return Err(e);
        }
        if self.origin.is_none() { self.origin = Some(pts); }
        let data = stored.as_slice();
        // Compare all Y/U/V bytes once. The result is valid only for this
        // accepted predecessor, never across reset or a rejected input.
        let repeated = self.stats.bypass_reason == 0 && (self.previous.is_some() || self.parallel.is_some())
            && self.frames.get(&(self.input - 1)).is_some_and(|frame| frame.data.as_slice() == data);
        #[cfg(feature = "vulkan")]
        if self.stats.bypass_reason == 0 && self.gpu.as_mut().is_some_and(|gpu|
            gpu.stage_source(self.input, data, repeated).is_err()) {
            self.retire_gpu();
            self.stats.backend = 1;
        }
        let analysis = (|| -> Result<(), i32> {
        if self.stats.bypass_reason == 0 && self.parallel.is_some() {
            // The analyser thread gets its own copy; the queued source stays readable here.
            let mut copy = self.recycled_frames.pop().unwrap_or_default();
            copy.clear();
            copy.extend_from_slice(data);
            let input = self.input;
            if let Err(copy) = self.parallel.as_mut().unwrap().submit(input, copy, repeated, hints) {
                self.recycle_frame(copy);
                return Err(-1);
            }
            return Ok(());
        }
        if self.stats.bypass_reason == 0 {
            // Exact repeated source pictures can share the previous super
            // frame and the analysis of an identical pair. No sampled hashes,
            // luma-only comparison or guessed static vectors are used.
            if repeated {
                let previous = self.previous.as_ref().unwrap();
                if self.repeated_vectors.is_none() {
                    let vectors = self.pool.install(|| self.analyser.analyse(previous, previous))
                        .map_err(|_| -1)?;
                    self.repeated_vectors = Some(Arc::new(vectors));
                }
                self.smoother.set_vectors(self.input - 1, self.repeated_vectors.as_ref().unwrap().clone());
                if self.stats.backend == 1 && self.smoother.uses_super() {
                    self.pool.install(|| self.smoother.repeat_super(self.input, previous)).map_err(|_| -1)?;
                }
            } else {
                self.repeated_vectors = None;
                // The normal CPU analyser still enters the session pool
                // once for both stages. The explicit benchmark path builds
                // the same superframe then uses the existing Vulkan device.
                #[cfg(feature="vulkan")]
                let use_experimental=self.experimental_motion && self.gpu.is_some();
                #[cfg(not(feature="vulkan"))]
                let use_experimental=false;
                let (current, vectors) = if use_experimental {
                    #[cfg(feature="vulkan")]
                    {
                        let current=self.pool.install(||self.builder.build(data)).map_err(|_|-1)?;
                        let vectors=if let Some(previous)=self.previous.as_ref(){
                            match self.gpu.as_mut().unwrap().experimental_motion(&self.builder,previous,&current,&self.analyser.vector_header(),Some(self.input-1),self.gpu_motion){
                                Ok(vectors)=>{
                                    self.experimental_motion_pairs+=1;
                                    Some(vectors)
                                }
                                Err(_) if self.gpu_motion && !self.gpu.as_ref().unwrap().is_stalled()=>{
                                    // Player option: the CPU search takes over for the rest of the
                                    // run; Vulkan synthesis is unaffected by a rejected search.
                                    self.experimental_motion_failures+=1;
                                    self.experimental_motion=false;
                                    self.gpu_motion=false;
                                    Some(self.pool.install(||self.analyser.analyse(previous,&current)).map_err(|_|-1)?)
                                }
                                Err(_)=>{
                                    // Never silently benchmark a mixed GPU/CPU
                                    // analyser as a successful experimental run.
                                    self.experimental_motion_failures+=1;
                                    self.experimental_motion=false;
                                    // Field-level retirement: `previous` is still borrowed.
                                    self.prefetched=None;
                                    if let Some(gpu)=self.gpu.take(){gpu.retire();}
                                    self.stats.backend=1;
                                    // A rejected experimental packet never
                                    // replaces the upstream CPU result.
                                    Some(self.pool.install(||self.analyser.analyse(previous,&current)).map_err(|_|-1)?)
                                }
                            }
                        }else{None};
                        (current,vectors)
                    }
                    #[cfg(not(feature="vulkan"))]
                    unreachable!()
                }else{
                    let (builder, analyser, previous) = (&self.builder, &self.analyser, &self.previous);
                    #[cfg(feature = "vulkan")]
                    let history = &mut self.codec_history;
                    #[cfg(not(feature = "vulkan"))]
                    let history = &mut ();
                    self.pool.install(|| {
                        let current = builder.build(data).map_err(|_| -1)?;
                        let vectors = previous.as_ref()
                            .map(|previous| analyse_pair(builder, analyser, previous, &current, hints.as_deref(), history))
                            .transpose().map_err(|_| -1)?;
                        Ok::<_, i32>((current, vectors))
                    })?
                };
                if let Some(vectors) = vectors {
                    self.smoother.set_vectors(self.input - 1, Arc::new(vectors));
                }
                if self.stats.backend == 1 && self.smoother.uses_super() {
                    self.pool.install(|| self.smoother.set_super(self.input, &current)).map_err(|_| -1)?;
                }
                self.previous = Some(current);
            }
        }
        Ok(())
        })();
        if let Err(error) = analysis {
            #[cfg(feature = "vulkan")]
            if let Some(gpu) = self.gpu.as_mut() { gpu.discard_source(self.input); }
            self.recycle_frame(stored);
            if self.input == 0 { self.origin = None; }
            return Err(error);
        }
        self.frames.insert(self.input, Source { data: stored, pts });
        self.input += 1;
        self.stats.input_frames += 1;
        let cost = begin.elapsed().as_micros() as u64;
        self.stats.queued_frames = self.frames.len() as u32;
        if self.parallel.is_some() && self.stats.bypass_reason == 0 {
            // Copy and GPU upload only; the search is accounted when its result arrives.
            self.window_cost_us += cost;
            return Ok(());
        }
        self.stats.analysis_us += cost;
        self.window_cost_us += cost;
        let input = self.input;
        self.account_input(cost, input);
        Ok(())
    }

    /// Overload and adaptive bookkeeping for one analysed input (`inputs`: analysed inputs of
    /// this timeline, including it). The caller already added `cost` to the counters.
    fn account_input(&mut self, cost: u64, inputs: i32) {
        self.window_inputs += 1;
        // Fail fast on grossly inadequate decoding+analysis devices; do not
        // wait several source-seconds while processing them far below real time.
        let adaptive = self.config.preset == ADAPTIVE_PRESET
            && self.adaptive_level < MAX_ADAPTIVE_LEVEL && self.stats.bypass_reason == 0;
        let analysis_limit = if adaptive {
            (self.source_time(1) as u64 * 4 / 5).max(5_000)
        } else {
            (self.source_time(1) as u64 * 2).max(75_000)
        };
        // The first source-seconds of an engine carry one-time setup (pipeline and shader
        // creation, first GPU uploads, display mode switch): no verdict on steady playback.
        // Only a grossly hopeless device is cut off there.
        let starting = self.stats.input_frames < self.startup_inputs();
        if self.stats.bypass_reason == 0 && starting {
            if cost > STARTUP_SAFETY_US { self.bypass(1); }
            self.slow_inputs = 0;
        } else if self.stats.bypass_reason == 0 && inputs > 1 && cost > analysis_limit {
            self.slow_inputs += 1;
            if cost > 500_000 {
                // Keep the existing absolute safety ceiling even in adaptive mode.
                self.bypass(1);
            } else if self.slow_inputs >= 2 && !self.reduce_analysis_effort() {
                self.bypass(1);
            }
        } else {
            self.slow_inputs = 0;
        }
        // A full source-second window amortizes multi-output synthesis and analysis.
        // Two slow windows are required; initial shader setup is excluded.
        if self.stats.bypass_reason == 0 && self.window_inputs as i64 * self.source_time(1) >= 1_000_000 {
            // In parallel mode the search and the synthesis run at the same time: the longer
            // stage, not their sum, has to fit into the source-second.
            let window_cost = if self.parallel.is_some() {
                self.window_analysis_us.max(self.window_cost_us.saturating_sub(self.window_analysis_us))
            } else { self.window_cost_us };
            if self.stats.input_frames >= (self.window_inputs * 2) as u64 && !starting
                && window_cost > 850_000
            {
                self.slow_windows += 1;
                self.settled = false;
            } else {
                self.slow_windows = 0;
            }
            // A static scene may legitimately produce no novel pixels. Require
            // actual target-cadence output in this window, not lifetime novelty.
            // Lookahead costs up to a few source ticks; a full later window
            // must still have delivered more output ticks than source inputs.
            let cadence = self.stats.output_frames.saturating_sub(self.window_output_base);
            if self.slow_windows == 0 && self.stats.input_frames >= (self.window_inputs * 2) as u64
                && cadence > u64::from(self.window_inputs)
            {
                if !self.settled { SETTLED.fetch_add(1, std::sync::atomic::Ordering::Relaxed); }
                self.settled = true;
            }
            let comfortable = self.stats.input_frames > (self.window_inputs * 2) as u64
                && window_cost < ADAPTIVE_RECOVERY_COST_US;
            self.window_inputs = 0;
            self.window_cost_us = 0;
            self.window_analysis_us = 0;
            self.window_output_base = self.stats.output_frames;
            if let Some(age) = self.recovery_probation.as_mut() {
                *age += 1;
                if *age >= ADAPTIVE_RECOVERY_PROBATION { self.recovery_probation = None; }
            }
            if (self.slow_windows >= 2 || adaptive && self.slow_windows >= 1)
                && !self.reduce_analysis_effort() {
                self.bypass(1);
            } else if self.slow_windows == 0 && window_cost > 0 {
                self.fast_windows = if comfortable { self.fast_windows + 1 } else { 0 };
                if self.fast_windows >= ADAPTIVE_RECOVERY_WINDOWS {
                    self.fast_windows = 0;
                    self.restore_analysis_effort();
                }
            }
        }
    }

    /// Switches the motion search to its own thread, one pair ahead of synthesis. Only with
    /// Vulkan synthesis (CPU synthesis needs the super frames here) and the upstream analyser;
    /// switching on later continues the current timeline. Idempotent.
    pub fn enable_parallel(&mut self) -> Result<(), String> {
        if self.parallel.is_some() { return Ok(()); }
        #[cfg(feature = "vulkan")]
        {
            if self.gpu.is_none() || self.stats.backend != 2 || self.experimental_motion
                || self.stats.bypass_reason != 0 {
                return Err("parallel analysis needs Vulkan synthesis".into());
            }
            let analyser = Analyser::with_options(&self.builder,
                &format!("{},fast:{}}}", self.analysis_options, self.adaptive_level))?;
            if analyser.vector_header() != self.analyser.vector_header() {
                return Err("analyser mismatch".into());
            }
            let previous = self.previous.take();
            let analysed = if previous.is_some() { self.input } else { 0 };
            match parallel_analysis::ParallelAnalysis::new(self.builder, analyser, self.pool.clone(), previous, analysed) {
                Ok(parallel) => {
                    self.parallel = Some(parallel);
                    self.repeated_vectors = None;
                    self.window_analysis_us = 0;
                    Ok(())
                }
                Err(error) => Err(error),
            }
        }
        #[cfg(not(feature = "vulkan"))]
        Err("parallel analysis requires Vulkan".into())
    }

    /// Decoder motion vectors of the picture with `pts`, used by its push only (codec vectors).
    #[cfg(feature = "vulkan")]
    pub fn set_hints(&mut self, pts: i64, hints: Vec<codec_vectors::Hint>) {
        self.hints = Some((pts, hints));
    }

    /// Motion search on the GPU (the hierarchical Vulkan search, `motion_search.rs`) instead of
    /// the upstream CPU analyser; the app's "GPU motion search" (adapter option `gpumotion=1`).
    /// Unlike the benchmark switch it may start mid-stream and with the adaptive preset (whose
    /// effort levels only concern the CPU search). Not together with parallel analysis. A GPU
    /// failure falls back to the CPU analyser and CPU synthesis as before.
    #[cfg(feature = "vulkan")]
    pub fn enable_gpu_motion(&mut self) -> Result<(), String> {
        if self.gpu_motion { return Ok(()); }
        if self.experimental_motion || self.gpu.is_none() || self.stats.backend != 2 || self.stats.bypass_reason != 0
            || self.parallel.is_some() || !motion_search::MotionSearch::supported_as(&self.analyser.vector_header(), true) {
            return Err("GPU motion search not possible here".into());
        }
        self.experimental_motion = true;
        self.gpu_motion = true;
        Ok(())
    }

    /// Inputs whose vectors are known (all pushed inputs without parallel analysis).
    fn vectors_through(&self) -> i32 {
        self.parallel.as_ref().map_or(self.input, |p| p.analysed().min(self.input))
    }

    /// Applies finished parallel searches in input order; with `wait_for`, waits until the
    /// vectors through that input are known. A failed search or a lost thread ends the run
    /// like a synchronous analysis error would (engine bypass 3).
    fn collect_analysis(&mut self, wait_for: Option<i32>) {
        loop {
            let Some(parallel) = self.parallel.as_mut() else { return };
            if self.stats.backend != 2 {
                // Vulkan synthesis was lost: CPU synthesis cannot use this history.
                self.parallel = None;
                self.bypass(3);
                return;
            }
            let block = wait_for.is_some_and(|input| parallel.analysed() <= input);
            let Some(done) = parallel.poll(block) else {
                if parallel.failed() { self.parallel = None; self.bypass(3); }
                return;
            };
            self.recycle_frame(done.data);
            if !done.current || self.stats.bypass_reason != 0 { continue; }
            match done.vectors {
                Err(_) => { self.bypass(3); return; }
                Ok(vectors) => {
                    if let Some(vectors) = vectors { self.smoother.set_vectors(done.index - 1, vectors); }
                    self.stats.analysis_us += done.cost_us;
                    self.window_cost_us += done.cost_us;
                    self.window_analysis_us += done.cost_us;
                    self.account_input(done.cost_us, done.index + 1);
                }
            }
        }
    }

    // Warm-up originals were already sent to the player. Keep their real
    // motion history, but advance the output clock without emitting or
    // counting any of those ticks. The next output must be strictly newer.
    #[cfg(any(test, target_os = "android"))]
    fn prime_source(&mut self, data: &[u8], pts: i64) -> Result<(), i32> {
        if let Err(code) = self.push(data, pts) {
            if code != -3 { return Err(code); }
            self.reset().map_err(|_| -1)?;
            self.push(data, pts)?;
        }
        let origin = self.origin.ok_or(-1)?;
        // At most five output ticks per input plus rounding tolerance.
        // Never iterate over a discontinuous or unbounded timestamp.
        let mut skipped = 0;
        while origin.checked_add((self.output as i128 * 1_000_000 * self.config.target_den as i128
            / self.config.target_num as i128) as i64).ok_or(-1)? <= pts {
            self.output += 1;
            skipped += 1;
            if skipped > 8 { return Err(-3); }
        }
        self.last_output = Some(pts);
        Ok(())
    }

    #[cfg(any(test, target_os = "android"))]
    fn claim_primed(&mut self, last_forwarded: Option<i64>, next_pts: i64) -> Result<(), String> {
        let expected = self.origin.and_then(|origin| origin.checked_add(self.source_time(self.input)));
        let contiguous = self.input > 0 && self.last_output == last_forwarded
            && expected.is_some_and(|pts| (i128::from(pts)-i128::from(next_pts)).abs()
                <= i128::from((self.source_time(1)/4).max(3000)))
            && last_forwarded.is_some_and(|pts| next_pts > pts);
        // If decoding ran ahead, or a gap/seek intervened, only carry the
        // prepared resources forward. Never output obsolete source pictures.
        if (!contiguous && self.input > 0) || self.stats.bypass_reason != 0 {
            self.reset()?;
        }
        // Preparation work is not presented output or a playback sample.
        self.stats.input_frames = 0;
        self.stats.output_frames = 0;
        self.stats.interpolated_frames = 0;
        self.stats.analysis_us = 0;
        self.stats.synthesis_us = 0;
        self.window_cost_us = 0;
        self.window_inputs = 0;
        self.window_output_base = 0;
        self.slow_windows = 0;
        self.slow_inputs = 0;
        self.settled = false;
        Ok(())
    }

    /// Inputs of the start-up grace ([STARTUP_GRACE_US] of source time, at least 2).
    fn startup_inputs(&self) -> u64 {
        let frame = self.source_time(1).max(1) as u64;
        STARTUP_GRACE_US.div_ceil(frame).max(2)
    }

    fn source_time(&self, index: i32) -> i64 {
        (index as i128 * 1_000_000 * self.config.source_den as i128
            / self.config.source_num as i128) as i64
    }

    pub fn bypass(&mut self, reason: u32) {
        self.stats.bypass_reason = reason.max(1);
        self.settled = false;
        self.previous = None;
        self.repeated_vectors = None;
        if let Some(parallel) = self.parallel.as_mut() { parallel.reset(); }
        #[cfg(feature = "vulkan")]
        { self.codec_history = None; self.hints = None; }
        self.smoother.forget_before(self.input);
        #[cfg(feature = "vulkan")]
        self.retire_gpu();
    }

    /// Never drop a stalled device on the player thread; see `Gpu::retire`.
    #[cfg(feature = "vulkan")]
    fn retire_gpu(&mut self) {
        self.prefetched = None;
        if let Some(gpu) = self.gpu.take() { gpu.retire(); }
    }

    fn required_input(&self, plan: [i32; 4]) -> i32 {
        // "1m"/"2m" snap pictures onto the next original as well (a copy of n+1): wait for it.
        // Uniform mode keeps its former latency.
        if plan[2] == plan[3] && scene_frame_mode(&self.config).0 != 0 { plan[1] }
        else if plan[2] == plan[3] { plan[0] }
        else if !self.needs_neighbors { plan[1] }
        else { plan[1].max(plan[3]) }
    }

    // Cheap preflight for adapters that must allocate an output picture
    // before visiting. Bypass may need to retire stale queued frames, so
    // conservatively return ready while any remain.
    fn ready(&mut self, eof: bool) -> bool {
        self.eof |= eof;
        if self.input == 0 { return false; }
        if self.stats.bypass_reason != 0 { return !self.frames.is_empty(); }
        let offset = (self.output as i128 * 1_000_000 * self.config.target_den as i128
            / self.config.target_num as i128) as i64;
        if self.eof { return offset < self.source_time(self.input); }
        self.collect_analysis(None);
        if self.stats.bypass_reason != 0 { return !self.frames.is_empty(); }
        let required = self.required_input(self.smoother.plan(self.output));
        required < self.vectors_through()
            // receive() waits for a search that is two pairs behind instead of returning none.
            || required < self.input && self.parallel.as_ref().is_some_and(|p| p.pending() >= 2)
    }

    pub fn receive(&mut self, out: &mut [u8], eof: bool) -> Result<Option<i64>, String> {
        if out.len() != self.frame_len() {
            return Err("invalid output size".into());
        }
        self.receive_target(OutputTarget::Slice(out), eof)
    }

    /// The consumer is invoked exactly once per output, synchronously.
    /// GPU readback/source storage is borrowed directly. CPU synthesis
    /// uses a recycled packed buffer only when the caller has no slice.
    pub fn receive_visit(&mut self, mut visit: impl FnMut(&[u8]), eof: bool) -> Result<Option<i64>, String> {
        self.receive_target(OutputTarget::Visit(&mut visit), eof)
    }

    fn receive_target(&mut self, mut target: OutputTarget<'_>, eof: bool) -> Result<Option<i64>, String> {
        self.eof |= eof;
        if self.input == 0 {
            return Ok(None);
        }
        self.collect_analysis(None);
        if self.stats.bypass_reason != 0 {
            while let Some((_, source)) = self.frames.pop_first() {
                if self.last_output.is_some_and(|pts| source.pts <= pts) {
                    self.recycle_frame(source.data);
                    continue;
                }
                target.write(&source.data);
                self.recycle_frame(source.data);
                self.last_output = Some(source.pts);
                self.stats.output_frames += 1;
                self.stats.queued_frames = self.frames.len() as u32;
                return Ok(Some(source.pts));
            }
            return Ok(None);
        }
        let offset = (self.output as i128 * 1_000_000 * self.config.target_den as i128
            / self.config.target_num as i128) as i64;
        if self.eof && offset >= self.source_time(self.input) {
            return Ok(None);
        }
        // Validate timestamp before emitting into a caller-owned picture.
        let pts = self.origin.unwrap().checked_add(offset).ok_or("timestamp overflow")?;
        let plan = self.smoother.plan(self.output);
        // Algo 13 with flags=0 uses only the current pair. The upstream plan is
        // conservative and also requests neighbor vectors; waiting for those
        // would unnecessarily double latency. Algo 23 really needs neighbors.
        let required = self.required_input(plan);
        if !self.eof && required >= self.input {
            return Ok(None);
        }
        if required < self.input && required >= self.vectors_through() {
            // Parallel search still running for a needed pair. One pair behind: let the caller
            // push the next picture first (that overlap is the point); two behind or at the
            // end: wait for it.
            let wait = self.eof || self.parallel.as_ref().is_some_and(|p| p.pending() >= 2);
            if !wait { return Ok(None); }
            self.collect_analysis(Some(required));
            if self.stats.bypass_reason != 0 { return self.receive_target(target, false); }
            if required >= self.vectors_through() { return Ok(None); }
        }
        // At EOF there are no future vectors. Copy the last known frame for the
        // short tail; never manufacture motion across an absent future frame.
        if self.eof && required >= self.input {
            target.write(&self.frames.last_key_value().ok_or("empty tail")?.1.data);
        } else {
            let begin = Instant::now();
            let mut novel = false;
            let is_novel = |data: &[u8]| {
                self.frames.get(&plan[0]).is_some_and(|s| s.data.as_ptr() != data.as_ptr() && s.data.as_slice() != data)
                    && self.frames.get(&plan[1]).is_some_and(|s| s.data.as_ptr() != data.as_ptr() && s.data.as_slice() != data)
            };
            #[cfg(feature = "vulkan")]
            let mut emit = |data: &[u8]| {
                novel = is_novel(data);
                target.write(data);
            };
            #[cfg(feature = "vulkan")]
            let gpu_done = if self.prefetched.take() == Some(self.output) {
                if self.gpu.as_mut().is_some_and(|gpu| gpu.finish_prefetched(&mut emit).is_ok()) {
                    GPU_FRAMES.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    true
                } else {
                    // Field-level retirement: `emit` still borrows the frames.
                    if let Some(gpu) = self.gpu.take() { gpu.retire(); }
                    self.stats.backend = 1;
                    false
                }
            } else if self.gpu.is_some() {
                // Prefetch a ready consecutive output from the same or
                // adjacent source pair, never across a seek, EOF tail or
                // lookahead gap. Bound extra GPU readback storage to <=1080p.
                let next_index = self.output + 1;
                let next_plan = self.smoother.plan(next_index);
                let next_offset = (next_index as i128 * 1_000_000 * self.config.target_den as i128
                    / self.config.target_num as i128) as i64;
                let can_prefetch = self.frame_len() <= 1920 * 1080 * 3 / 2
                    && next_plan[0] >= plan[0] && next_plan[0] <= plan[0] + 1
                    && self.required_input(next_plan) < self.vectors_through()
                    && (!self.eof || next_offset < self.source_time(self.input));
                #[cfg(test)]
                let can_prefetch = can_prefetch && !self.disable_prefetch;
                use svpflow_core::smooth_engine::Output;
                match self.smoother.prepare_gpu(self.output) {
                    Output::Copy(k) => {
                        emit(&self.frames.get(&k).ok_or("missing copy")?.data);
                        true
                    }
                    Output::Gpu(job) => {
                        let current = &self.frames.get(&job.n).ok_or("missing current")?.data;
                        let next = &self.frames.get(&(job.n + 1)).ok_or("missing next")?.data;
                        let next_job = if can_prefetch {
                            match self.smoother.prepare_gpu(next_index) {
                                Output::Gpu(next_job) if next_job.n >= job.n && next_job.n <= job.n + 1
                                    && self.frames.contains_key(&next_job.n)
                                    && self.frames.contains_key(&(next_job.n + 1)) => Some(next_job),
                                _ => None,
                            }
                        } else { None };
                        let gpu = self.gpu.as_mut().unwrap();
                        let result = if let Some(next_job) = next_job {
                            let following = [&self.frames[&next_job.n].data[..], &self.frames[&(next_job.n + 1)].data[..]];
                            let result = gpu.render_pair(&job, &next_job, [current, next], following, &mut emit);
                            if result.is_ok() { self.prefetched = Some(next_index); }
                            result
                        } else {
                            gpu.render(&job, current, next, &mut emit)
                        };
                        match result {
                            Ok(()) => {
                                GPU_FRAMES.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                                true
                            }
                            Err(error) => {
                                #[cfg(test)]
                                eprintln!("SVP Vulkan synthesis fallback at output {}: {error}",self.output);
                                #[cfg(not(test))]
                                let _=error;
                                // Field-level retirement: `emit` still borrows the frames.
                                self.prefetched = None;
                                if let Some(gpu) = self.gpu.take() { gpu.retire(); }
                                self.stats.backend = 1;
                                false
                            }
                        }
                    }
                    _ => false,
                }
            } else {
                false
            };
            #[cfg(not(feature = "vulkan"))]
            let gpu_done = false;
            if !gpu_done {
                match &mut target {
                    OutputTarget::Slice(out) => {
                        self.pool.install(|| self.smoother.render_into(self.output, out, &self.frames, &self.builder))?;
                        novel = is_novel(out);
                    }
                    OutputTarget::Visit(visit) => {
                        let mut scratch = self.recycled_frames.pop().unwrap_or_default();
                        let result = self.pool.install(|| self.smoother.render_borrowed(
                            self.output, &mut scratch, &self.frames, &self.builder));
                        // Keep the foreign callback on the original caller
                        // thread. Retained source or scratch is borrowed only
                        // until the synchronous callback returns.
                        let result = result.map(|data| {
                            novel = is_novel(data);
                            visit(data);
                        });
                        if scratch.capacity()!=0 { self.recycle_frame(scratch); }
                        result?;
                    }
                }
            }
            let cost = begin.elapsed().as_micros() as u64;
            self.stats.synthesis_us += cost;
            self.window_cost_us += cost;
            // Count novel pictures, not merely fractional output timestamps:
            // scene cuts and unchanged images can legitimately be copies.
            if novel {
                self.stats.interpolated_frames += 1;
                INTERPOLATED.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
        }
        self.output += 1;
        self.stats.output_frames += 1;
        HOST_TARGET_OUTPUTS.fetch_add(1,std::sync::atomic::Ordering::Relaxed);
        self.last_output = Some(pts);
        let keep = self.smoother.plan(self.output)[0].saturating_sub(3);
        while self.frames.first_key_value().is_some_and(|(key, _)| *key < keep) {
            let (_, source) = self.frames.pop_first().unwrap();
            self.recycle_frame(source.data);
        }
        self.smoother.forget_before(keep);
        self.stats.queued_frames = self.frames.len() as u32;
        Ok(Some(pts))
    }

    pub fn stats(&self) -> Stats {
        self.stats
    }

    pub fn settled(&self) -> bool {
        self.settled && self.stats.bypass_reason == 0
    }
}

/// [Config::scene] bits 0..7: scene-cut sensitivity (0..3). Bits 8..15: frame mode (0 uniform,
/// as before; 1 "1m"; 2 "2m", fewer interpolated pictures and artifacts). Bit 16: blend the two
/// pictures at a scene cut instead of repeating one. Zero high bits keep the former behaviour.
pub const SCENE_SENSITIVITY_MASK: u32 = 0xff;
pub const SCENE_FRAME_MODE_SHIFT: u32 = 8;
pub const SCENE_BLEND_BIT: u32 = 1 << 16;

fn scene_field_valid(scene: u32) -> bool {
    scene & SCENE_SENSITIVITY_MASK <= 3
        && (scene >> SCENE_FRAME_MODE_SHIFT) & 0xff <= 2
        && scene & !(SCENE_SENSITIVITY_MASK | (0xff << SCENE_FRAME_MODE_SHIFT) | SCENE_BLEND_BIT) == 0
}

/// Upstream frame mode and scene blend for this configuration. "2m" needs clearly more than twice
/// the source rate: upstream rejects it below 2×, and from 2× to about 2.1× it synthesizes no or
/// almost no picture (25 → 50, 30 → 60: none; 24 → 50: 4 %), so motion would not be smoothed at
/// all. Below 2.2× it runs as "1m".
fn scene_frame_mode(c: &Config) -> (u32, bool) {
    let mode = (c.scene >> SCENE_FRAME_MODE_SHIFT) & 0xff;
    let wide = 10 * u64::from(c.target_num) * u64::from(c.source_den)
        >= 22 * u64::from(c.source_num) * u64::from(c.target_den);
    (if mode == 2 && !wide { 1 } else { mode }, c.scene & SCENE_BLEND_BIT != 0)
}

/// Optional capability: this engine understands the frame-mode and blend bits of
/// [Config::scene]. Adapters look it up with dlsym and leave the bits clear without it.
#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_scene_modes() -> u32 {
    1
}

#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_abi() -> u32 {
    AMBIENTSVP_ABI
}

#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_enabled() -> i32 {
    ENABLED.load(std::sync::atomic::Ordering::Acquire) as i32
}
#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_set_enabled(enabled: i32) {
    ENABLED.store(enabled != 0, std::sync::atomic::Ordering::Release);
}
// Kotlin passes the app-private directory as UTF-8 bytes, not a C string.
// The JNI handle never escapes this call. No public C API accepts cache files.
#[cfg(all(target_os = "android", feature = "vulkan"))]
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_setCacheDirectory(
    env: *mut jni_sys::JNIEnv,
    _this: jni_sys::jobject,
    path: jni_sys::jbyteArray,
) -> jni_sys::jboolean {
    if env.is_null() || path.is_null() { return 0; }
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: JNI supplies a live thread-local env and array for this call.
        let Some(table) = (unsafe { (*env).as_ref() }) else { return 0; };
        let (Some(len), Some(read), Some(exception)) =
            (table.GetArrayLength, table.GetByteArrayRegion, table.ExceptionCheck)
        else { return 0; };
        let size = unsafe { len(env, path) };
        if !(1..=4096).contains(&size) || unsafe { exception(env) } != 0 { return 0; }
        let mut bytes = vec![0u8; size as usize];
        unsafe { read(env, path, 0, size, bytes.as_mut_ptr().cast()) };
        if unsafe { exception(env) } != 0 { return 0; }
        pipeline_cache::configure(&bytes) as jni_sys::jboolean
    })).unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_setEnabled(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    enabled: u8,
) {
    ambient_svp_set_enabled(enabled as i32);
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_abi(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> i32 {
    ambient_svp_abi() as i32
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_interpolatedFrames(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> i64 {
    INTERPOLATED.load(std::sync::atomic::Ordering::Relaxed) as i64
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_hostTargetOutputs(
    _: *mut std::ffi::c_void, _: *mut std::ffi::c_void,
) -> i64 { HOST_TARGET_OUTPUTS.load(std::sync::atomic::Ordering::Relaxed) as i64 }
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_settledCount(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> i64 {
    SETTLED.load(std::sync::atomic::Ordering::Relaxed) as i64
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_gpuFrames(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> i64 {
    GPU_FRAMES.load(std::sync::atomic::Ordering::Relaxed) as i64
}
// A separate transport counter: generated GPU ticks do not prove pixel novelty.
#[cfg(all(target_os="android",feature="vulkan"))]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_residentOutputs(
    _env:*mut std::ffi::c_void,_class:*mut std::ffi::c_void,
)->i64 {
    ANDROID_RESIDENT_OUTPUTS.load(std::sync::atomic::Ordering::Relaxed) as i64
}
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ambient_tv_ui_player_backend_SvpNative_enabled(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
) -> u8 {
    ambient_svp_enabled() as u8
}

// A single background preparation slot bounds CPU/GPU work during rapid
// filter toggles. Only configuration and optional owned packed source bytes
// cross the thread boundary; no player references or callbacks are retained.
// The rendezvous channel keeps
// an unclaimed engine on the worker so cancellation never destroys it on the
// playback thread. Android adapters keep this library mapped (RTLD_NODELETE).
#[cfg(any(test, target_os = "android"))]
mod async_prepare {
    use super::*;
    use std::sync::{atomic::{AtomicBool, Ordering}, mpsc};
    static BUSY: AtomicBool = AtomicBool::new(false);
    pub struct Prepare(pub mpsc::Receiver<Option<AmbientSvp>>, Option<WarmState>);
    struct WarmState {
        buffers: mpsc::Receiver<Vec<u8>>,
        sources: mpsc::SyncSender<(Vec<u8>, i64)>,
        last_forwarded: Option<i64>,
        invalidated: bool,
    }
    impl Prepare {
        pub(super) fn invalidate(&mut self) {
            if let Some(warm)=self.1.as_mut() { warm.invalidated=true; }
        }
        pub(super) fn step(&mut self, pts: i64, fill: impl FnOnce(&mut [u8]) -> bool)
            -> Result<Option<AmbientSvp>, ()> {
            let warm = self.1.as_mut().ok_or(())?;
            match self.0.try_recv() {
                Ok(Some(mut engine)) => {
                    engine.claim_primed(if warm.invalidated { None } else { warm.last_forwarded }, pts)
                        .map_err(|_| ())?;
                    return Ok(Some(engine));
                }
                Err(mpsc::TryRecvError::Empty) => (),
                _ => return Err(()),
            }
            // Only copy when the worker has supplied an already allocated
            // buffer. At most one outstanding copy; no wait or allocation
            // is required on the adapter thread.
            if !warm.invalidated {
                if let Ok(mut buffer) = warm.buffers.try_recv() {
                    if fill(&mut buffer) { let _ = warm.sources.try_send((buffer, pts)); }
                }
            }
            warm.last_forwarded = Some(pts);
            Ok(None)
        }
    }

    fn prime(engine: &mut AmbientSvp, buffers: mpsc::SyncSender<Vec<u8>>,
        sources: mpsc::Receiver<(Vec<u8>,i64)>) -> Result<(), ()> {
        // Three contiguous originals cover pairwise and extended lookahead.
        // At most six offers, no more than half a second waiting per offer.
        for _ in 0..6 {
            let mut buffer = engine.recycled_frames.pop().unwrap_or_default();
            if buffer.try_reserve_exact(engine.frame_len().saturating_sub(buffer.len())).is_err() { break; }
            buffer.resize(engine.frame_len(), 0);
            if buffers.send(buffer).is_err() { return Err(()); }
            let (buffer,pts) = match sources.recv_timeout(std::time::Duration::from_millis(500)) {
                Ok(input) => input,
                Err(mpsc::RecvTimeoutError::Timeout) => break,
                Err(mpsc::RecvTimeoutError::Disconnected) => return Err(()),
            };
            let result = engine.prime_source(&buffer,pts);
            engine.recycle_frame(buffer);
            if result.is_err() { engine.reset().map_err(|_| ())?; break; }
            if engine.input >= 3 || engine.stats.bypass_reason != 0 { break; }
        }
        Ok(())
    }
    pub(crate) struct Slot;
    impl Drop for Slot {
        fn drop(&mut self) { BUSY.store(false, Ordering::Release); }
    }
    impl Slot {
        pub(crate) fn acquire() -> Option<Self> {
            BUSY.compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire).ok().map(|_| Self)
        }
    }

    pub fn start(config: Config) -> Result<Option<Prepare>, ()> {
        spawn(config,false)
    }
    pub(super) fn start_warm(config: Config) -> Result<Option<Prepare>, ()> {
        spawn(config,true)
    }
    fn spawn(config: Config, warm: bool) -> Result<Option<Prepare>, ()> {
        let Some(slot) = Slot::acquire() else { return Ok(None); };
        let (send, receive) = mpsc::sync_channel(0);
        let (buffer_tx, buffer_rx) = mpsc::sync_channel(1);
        let (source_tx, source_rx) = mpsc::sync_channel(1);
        // The closure owns Slot even on spawn failure, so capacity is restored.
        std::thread::Builder::new().name("svp-prepare".into()).spawn(move || {
            let _slot = slot;
            let result = catch_unwind(AssertUnwindSafe(|| {
                let mut engine = AmbientSvp::new_inner(config, true).ok()?;
                engine.prewarm_input_storage();
                #[cfg(feature = "vulkan")]
                engine.warm_initial_pipelines();
                if warm { prime(&mut engine,buffer_tx,source_rx).ok()?; }
                Some(engine)
            })).ok().flatten();
            // Cancelled receiver -> drop any completed GPU on this worker.
            let _ = send.send(result);
        }).map_err(|_| ())?;
        Ok(Some(Prepare(receive, warm.then_some(WarmState {
            buffers: buffer_rx, sources: source_tx, last_forwarded: None, invalidated: false,
        }))))
    }

    #[cfg(test)]
    #[test]
    fn cancellation_and_claim_release_the_bounded_preparation_slot() {
        let c = Config { abi: AMBIENTSVP_ABI, width:64, height:64,
            source_num:24, source_den:1, target_num:48, target_den:1,
            preset:1, backend:1, threads:1, artifacts:0, scene:0,
            algo:13, block:16, overlap:1, pel:1, search:1 };
        let abandoned = start(c).unwrap().unwrap();
        assert!(start(c).unwrap().is_none());
        drop(abandoned);
        let deadline = Instant::now()+std::time::Duration::from_secs(10);
        let prepared = loop {
            if let Some(job) = start(c).unwrap() { break job; }
            assert!(Instant::now()<deadline,"cancelled worker did not retire");
            std::thread::sleep(std::time::Duration::from_millis(1));
        };
        let engine = prepared.0.recv_timeout(std::time::Duration::from_secs(10)).unwrap().unwrap();
        assert_eq!(engine.stats().input_frames,0);
        assert_eq!(engine.stats().backend,1);
        assert_eq!(engine.stats().output_frames,0);
        assert_eq!(engine.recycled_frames.frames.len(),3);
        assert!(engine.recycled_frames.bytes <= 16*1024*1024);
        assert!(engine.frames.is_empty() && engine.previous.is_none() && engine.origin.is_none());
        let deadline=Instant::now()+std::time::Duration::from_secs(10);
        let mut live = loop {
            if let Some(job)=start_warm(c).unwrap(){break job;}
            assert!(Instant::now()<deadline,"legacy worker did not retire");
            std::thread::sleep(std::time::Duration::from_millis(1));
        };
        let mut n=0i64;
        let mut copied=0;
        let deadline=Instant::now()+std::time::Duration::from_secs(10);
        let prepared=loop {
            assert!(Instant::now()<deadline,"warm worker did not hand off");
            let pts=n*1_000_000/24;
            if let Some(engine)=live.step(pts,|dst|{dst.fill(128);copied+=1;true}).unwrap(){break engine;}
            n+=1;
            std::thread::sleep(std::time::Duration::from_millis(5));
        };
        assert!((1..=6).contains(&copied));
        assert_eq!(prepared.stats().output_frames,0);
        assert_eq!(prepared.stats().input_frames,0);
        // Keep the worker alive through a seek, but never claim any
        // motion history from before the discontinuity.
        let deadline=Instant::now()+std::time::Duration::from_secs(10);
        let mut flushed=loop {
            if let Some(job)=start_warm(c).unwrap(){break job;}
            assert!(Instant::now()<deadline);
            std::thread::sleep(std::time::Duration::from_millis(1));
        };
        let mut n=0i64;
        let mut invalidated=false;
        let claimed=loop {
            assert!(Instant::now()<deadline);
            let mut offered=false;
            if let Some(engine)=flushed.step(n*1_000_000/24,|dst|{
                assert!(!invalidated,"copy after seek invalidation");
                dst.fill(128);offered=true;true
            }).unwrap(){break engine;}
            if offered {flushed.invalidate();invalidated=true;}
            n+=1;
            std::thread::sleep(std::time::Duration::from_millis(5));
        };
        assert!(invalidated);
        assert!(claimed.input==0 && claimed.frames.is_empty());
    }
}

/// Optional Android-only preparation API, retaining the existing ABI and
/// synchronous entry point. Returns 1 started, 0 busy, -1 invalid/error.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_start(
    c: *const Config, out: *mut *mut async_prepare::Prepare,
) -> i32 {
    if out.is_null() || c.is_null() || ambient_svp_enabled()==0 { return -1; }
    unsafe { *out = std::ptr::null_mut(); }
    catch_unwind(AssertUnwindSafe(|| match async_prepare::start(unsafe { *c }) {
        Ok(Some(job)) => { unsafe { *out = Box::into_raw(Box::new(job)); } 1 },
        Ok(None) => 0,
        Err(()) => -1,
    })).unwrap_or(-1)
}

/// Optional live-source preparation. Frames offered by step are copied into
/// an owned worker buffer; the caller continues presenting the original.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_start_warm(
    c: *const Config, out: *mut *mut async_prepare::Prepare,
) -> i32 {
    if out.is_null() || c.is_null() || ambient_svp_enabled()==0 { return -1; }
    unsafe { *out = std::ptr::null_mut(); }
    catch_unwind(AssertUnwindSafe(|| match async_prepare::start_warm(unsafe { *c }) {
        Ok(Some(job)) => { unsafe { *out = Box::into_raw(Box::new(job)); } 1 },
        Ok(None) => 0,
        Err(()) => -1,
    })).unwrap_or(-1)
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_step(
    job: *mut async_prepare::Prepare, pts: i64, context: *mut std::ffi::c_void,
    fill: Option<unsafe extern "C" fn(*mut std::ffi::c_void,*mut u8,usize)->i32>,
    out: *mut *mut AmbientSvp,
) -> i32 {
    if job.is_null() || out.is_null() || fill.is_none() || ambient_svp_enabled()==0 { return -1; }
    unsafe { *out = std::ptr::null_mut(); }
    catch_unwind(AssertUnwindSafe(|| {
        match unsafe { &mut *job }.step(pts, |buffer|
            unsafe { fill.unwrap()(context,buffer.as_mut_ptr(),buffer.len()) == 0 }) {
            Ok(Some(engine)) => { unsafe { *out = Box::into_raw(Box::new(engine)); } 1 },
            Ok(None) => 0,
            Err(()) => -1,
        }
    })).unwrap_or(-1)
}

/// A flush invalidates copied source history but does not interrupt an
/// in-flight compilation on a compatible device. Claim returns empty history.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_discontinuity(job:*mut async_prepare::Prepare) {
    if !job.is_null() {
        let _=catch_unwind(AssertUnwindSafe(||unsafe{(&mut *job).invalidate()}));
    }
}

/// Nonblocking claim. The caller cancels/releases the preparation handle
/// exactly once, including after a successful claim.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_poll(
    job: *mut async_prepare::Prepare, out: *mut *mut AmbientSvp,
) -> i32 {
    if job.is_null() || out.is_null() { return -1; }
    unsafe { *out = std::ptr::null_mut(); }
    if ambient_svp_enabled()==0 { return -1; }
    catch_unwind(AssertUnwindSafe(|| match unsafe { &*job }.0.try_recv() {
        Ok(Some(engine)) => { unsafe { *out = Box::into_raw(Box::new(engine)); } 1 },
        Err(std::sync::mpsc::TryRecvError::Empty) => 0,
        _ => -1,
    })).unwrap_or(-1)
}

#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_prepare_cancel(job: *mut async_prepare::Prepare) {
    if !job.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| drop(unsafe { Box::from_raw(job) })));
    }
}

// Foreign buffers/handles must follow include/ambientsvp.h. Rust panics never
// unwind through a C player. A failed operation is an observable fallback.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_create(c: *const Config) -> *mut AmbientSvp {
    if ambient_svp_enabled() == 0 {
        return std::ptr::null_mut();
    }
    catch_unwind(AssertUnwindSafe(|| {
        let c = unsafe { c.as_ref() }?;
        AmbientSvp::new(*c).ok().map(|s| Box::into_raw(Box::new(s)))
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_destroy(s: *mut AmbientSvp) {
    if !s.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| drop(unsafe { Box::from_raw(s) })));
    }
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_reset(s: *mut AmbientSvp) -> i32 {
    if s.is_null() {
        return -1;
    }
    catch_unwind(AssertUnwindSafe(|| unsafe {
        (*s).reset().map_or(-1, |_| 0)
    }))
    .unwrap_or(-1)
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_push(
    s: *mut AmbientSvp,
    data: *const u8,
    len: usize,
    pts: i64,
) -> i32 {
    if s.is_null() || data.is_null() {
        return -1;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { &mut *s };
        if ambient_svp_enabled() == 0 {
            s.bypass(2);
        }
        if len != s.frame_len() {
            return -1;
        }
        s.push(unsafe { std::slice::from_raw_parts(data, len) }, pts)
            .map_or_else(|e| e, |_| 0)
    }))
    .unwrap_or(-1)
}
/// Optional adapter fast path. The synchronous C writer may fill exactly
/// len bytes and must not retain the pointer, re-enter the engine or unwind.
/// The caller owns context for the duration of this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_push_fill(
    s: *mut AmbientSvp,
    pts: i64,
    context: *mut std::ffi::c_void,
    fill: Option<unsafe extern "C" fn(*mut std::ffi::c_void, *mut u8, usize) -> i32>,
) -> i32 {
    if s.is_null() || fill.is_none() { return -1; }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { &mut *s };
        if ambient_svp_enabled() == 0 { s.bypass(2); }
        s.push_filled(pts, |dst| {
            let code = unsafe { fill.unwrap()(context, dst.as_mut_ptr(), dst.len()) };
            if code == 0 { Ok(()) } else { Err(-1) }
        }).map_or_else(|e| e, |_| 0)
    })).unwrap_or(-1)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_receive(
    s: *mut AmbientSvp,
    data: *mut u8,
    len: usize,
    pts: *mut i64,
    eof: i32,
) -> i32 {
    if s.is_null() || data.is_null() || pts.is_null() {
        return -1;
    }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { &mut *s };
        if ambient_svp_enabled() == 0 {
            s.bypass(2);
        }
        if len != s.frame_len() {
            return -1;
        }
        match s.receive(
            unsafe { std::slice::from_raw_parts_mut(data, len) },
            eof != 0,
        ) {
            Ok(Some(p)) => {
                unsafe {
                    *pts = p;
                }
                1
            }
            Ok(None) => 0,
            Err(_) => -1,
        }
    }))
    .unwrap_or(-1)
}
/// Optional allocation preflight, serialized with receive/push. Applies
/// the same process gate and EOF latch as receive; does not consume output.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ready(s: *mut AmbientSvp, eof: i32) -> i32 {
    if s.is_null() { return -1; }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { &mut *s };
        if ambient_svp_enabled() == 0 { s.bypass(2); }
        i32::from(s.ready(eof != 0))
    })).unwrap_or(-1)
}

/// Optional output visitor. Data is read-only and valid only during the
/// synchronous callback. The consumer must not retain it or re-enter SVP.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_receive_visit(
    s: *mut AmbientSvp,
    context: *mut std::ffi::c_void,
    visit: Option<unsafe extern "C" fn(*mut std::ffi::c_void, *const u8, usize)>,
    pts: *mut i64,
    eof: i32,
) -> i32 {
    if s.is_null() || pts.is_null() || visit.is_none() { return -1; }
    catch_unwind(AssertUnwindSafe(|| {
        let s = unsafe { &mut *s };
        if ambient_svp_enabled() == 0 { s.bypass(2); }
        match s.receive_visit(|data| unsafe {
            visit.unwrap()(context, data.as_ptr(), data.len());
        }, eof != 0) {
            Ok(Some(p)) => { unsafe { *pts = p; } 1 }
            Ok(None) => 0,
            Err(_) => -1,
        }
    })).unwrap_or(-1)
}

/// Optional pipelined front end (see `pipelined`). Takes over `*engine` and clears it; on
/// failure returns null and `*engine` stays a valid engine (its address may have changed).
/// `wake` is called from the worker thread whenever the adapter should look again and must
/// be thread-safe; `context` must outlive the pipeline.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_wrap(
    engine: *mut *mut AmbientSvp,
    wake: Option<pipelined::Wake>,
    context: *mut std::ffi::c_void,
) -> *mut pipelined::Pipelined {
    if engine.is_null() || unsafe { (*engine).is_null() } { return std::ptr::null_mut(); }
    catch_unwind(AssertUnwindSafe(|| {
        let owned = unsafe { *Box::from_raw(*engine) };
        unsafe { *engine = std::ptr::null_mut(); }
        match pipelined::Pipelined::new(owned, wake, context) {
            Ok(pipe) => Box::into_raw(Box::new(pipe)),
            Err(owned) => {
                unsafe { *engine = Box::into_raw(Box::new(owned)); }
                std::ptr::null_mut()
            }
        }
    })).unwrap_or(std::ptr::null_mut())
}

/// Joins the worker and releases the engine.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_destroy(pipe: *mut pipelined::Pipelined) {
    if !pipe.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| drop(unsafe { Box::from_raw(pipe) })));
    }
}

/// 1 when another source picture can be handed over now, else 0.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_room(pipe: *const pipelined::Pipelined) -> i32 {
    if pipe.is_null() { return 0; }
    i32::from(unsafe { &*pipe }.room())
}

/// 0 accepted, -2 no room yet, -1 failed. The writer follows `ambient_svp_push_fill`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_push_fill(
    pipe: *mut pipelined::Pipelined,
    pts: i64,
    context: *mut std::ffi::c_void,
    fill: Option<unsafe extern "C" fn(*mut std::ffi::c_void, *mut u8, usize) -> i32>,
) -> i32 {
    if pipe.is_null() || fill.is_none() { return -1; }
    catch_unwind(AssertUnwindSafe(|| unsafe { &mut *pipe }.push_filled(pts, |dst|
        unsafe { fill.unwrap()(context, dst.as_mut_ptr(), dst.len()) == 0 }))).unwrap_or(-1)
}

/// What is next, without consuming it: 1 a picture, 2 the drain marker, 0 nothing yet, -1 failed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_peek(pipe: *mut pipelined::Pipelined) -> i32 {
    if pipe.is_null() { return -1; }
    catch_unwind(AssertUnwindSafe(|| unsafe { &mut *pipe }.peek())).unwrap_or(-1)
}

/// 1 and `*pts` when a finished picture is next (it stays queued), else what peek reports
/// (0 nothing yet, 2 the drain marker, -1 failed).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_peek_pts(pipe: *mut pipelined::Pipelined, pts: *mut i64) -> i32 {
    if pipe.is_null() || pts.is_null() { return -1; }
    catch_unwind(AssertUnwindSafe(|| {
        let pipe = unsafe { &mut *pipe };
        match pipe.peek_pts() {
            Some(next) => { unsafe { *pts = next; } 1 }
            None => pipe.peek(),
        }
    })).unwrap_or(-1)
}

/// Consumes what peek reported: 1 a picture was visited (`*bypass` 1 for an original passed on
/// by a bypassed engine), 2 the drain marker, -1 otherwise.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_take(
    pipe: *mut pipelined::Pipelined,
    context: *mut std::ffi::c_void,
    visit: Option<unsafe extern "C" fn(*mut std::ffi::c_void, *const u8, usize)>,
    pts: *mut i64,
    bypass: *mut i32,
) -> i32 {
    if pipe.is_null() || pts.is_null() || bypass.is_null() || visit.is_none() { return -1; }
    catch_unwind(AssertUnwindSafe(|| {
        let pipe = unsafe { &mut *pipe };
        match pipe.peek() {
            1 => match pipe.take(|data| unsafe { visit.unwrap()(context, data.as_ptr(), data.len()) }) {
                Some((p, original)) => { unsafe { *pts = p; *bypass = i32::from(original); } 1 }
                None => -1,
            },
            2 => { let _ = pipe.take(|_| ()); 2 }
            _ => -1,
        }
    })).unwrap_or(-1)
}

/// End of stream: remaining pictures follow, then the drain marker. 0 ok, -1 failed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_drain(pipe: *mut pipelined::Pipelined) -> i32 {
    if pipe.is_null() { return -1; }
    catch_unwind(AssertUnwindSafe(|| if unsafe { &mut *pipe }.drain() { 0 } else { -1 })).unwrap_or(-1)
}

/// Seek: nothing produced before this call is delivered after it. 0 ok, -1 replace the pipeline.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_reset(pipe: *mut pipelined::Pipelined) -> i32 {
    if pipe.is_null() { return -1; }
    catch_unwind(AssertUnwindSafe(|| if unsafe { &mut *pipe }.reset() { 0 } else { -1 })).unwrap_or(-1)
}

/// The worker's last published statistics; `*settled` as `ambient_svp_settled`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_stats(
    pipe: *const pipelined::Pipelined, stats: *mut Stats, settled: *mut i32,
) -> i32 {
    if pipe.is_null() || stats.is_null() || settled.is_null() { return -1; }
    let (current, warm) = unsafe { &*pipe }.stats();
    unsafe { *stats = current; *settled = i32::from(warm); }
    0
}

/// 1 once the engine has settled after start or reset (see `AmbientSvp::settled`), else 0;
/// -1 for a null engine. Optional for loaders: older engines do not export it.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_settled(s: *const AmbientSvp) -> i32 {
    if s.is_null() {
        return -1;
    }
    unsafe { (*s).settled() as i32 }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_stats(s: *const AmbientSvp, stats: *mut Stats) -> i32 {
    if s.is_null() || stats.is_null() {
        return -1;
    }
    unsafe {
        *stats = (*s).stats();
    }
    0
}
/// Upper bound of decoder motion vectors per picture (4x4 partitions of an 8K picture).
#[cfg(feature = "vulkan")]
const MAX_HINTS: usize = 7680 * 4320 / 16;

#[cfg(feature = "vulkan")]
unsafe fn copy_hints(hints: *const codec_vectors::Hint, count: usize) -> Option<Vec<codec_vectors::Hint>> {
    if hints.is_null() || count == 0 || count > MAX_HINTS { return None; }
    Some(unsafe { std::slice::from_raw_parts(hints, count) }.to_vec())
}

/// Decoder motion vectors (FFmpeg AVMotionVector fields) of the picture with `pts`, for its
/// next push only (adapter option `codecmv=1`). 0 accepted, -1 rejected.
#[cfg(feature = "vulkan")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_push_hints(s: *mut AmbientSvp, pts: i64,
                                                hints: *const codec_vectors::Hint, count: usize) -> i32 {
    if s.is_null() { return -1; }
    let Some(hints) = (unsafe { copy_hints(hints, count) }) else { return -1 };
    catch_unwind(AssertUnwindSafe(|| unsafe { (*s).set_hints(pts, hints) })).map_or(-1, |()| 0)
}

/// `ambient_svp_push_hints` for the pipelined front end; call before the picture's push.
#[cfg(feature = "vulkan")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_pipe_push_hints(pipe: *mut pipelined::Pipelined, pts: i64,
                                                     hints: *const codec_vectors::Hint, count: usize) -> i32 {
    if pipe.is_null() { return -1; }
    let Some(hints) = (unsafe { copy_hints(hints, count) }) else { return -1 };
    catch_unwind(AssertUnwindSafe(|| unsafe { &mut *pipe }.push_hints(pts, hints))).map_or(-1, |ok| if ok { 0 } else { -1 })
}

/// Motion search on the GPU instead of the CPU (adapter option `gpumotion=1`). 0 on (or
/// already on), -1 not possible for this engine (it keeps the CPU search).
#[cfg(feature = "vulkan")]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_set_gpu_motion(s: *mut AmbientSvp, enabled: i32) -> i32 {
    if s.is_null() || enabled == 0 { return -1; }
    catch_unwind(AssertUnwindSafe(|| unsafe { (*s).enable_gpu_motion() }))
        .ok().and_then(Result::ok).map_or(-1, |()| 0)
}

/// Pairs analysed from decoder motion vectors since process start.
#[unsafe(no_mangle)]
pub extern "C" fn ambient_svp_codec_vector_pairs() -> u64 {
    CODEC_VECTOR_PAIRS.load(std::sync::atomic::Ordering::Relaxed)
}

/// Motion search on its own thread, one pair ahead of the Vulkan synthesis (adapter option
/// `parallel=1`). 0: on (or already on); -1: not possible for this engine (CPU synthesis,
/// experimental GPU search, bypass), which keeps running synchronously as before.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_set_parallel(s: *mut AmbientSvp, enabled: i32) -> i32 {
    if s.is_null() || enabled == 0 { return -1; }
    catch_unwind(AssertUnwindSafe(|| unsafe { (*s).enable_parallel() }))
        .ok().and_then(Result::ok).map_or(-1, |()| 0)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_bypass(s: *mut AmbientSvp, reason: u32) {
    if !s.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            (*s).bypass(reason);
        }));
    }
}

#[cfg(all(test, feature = "vulkan"))]
mod pipelining_tests {
    use super::*;

    fn config() -> Config {
        Config {
            abi: AMBIENTSVP_ABI, width: 96, height: 66,
            source_num: 24, source_den: 1, target_num: 120, target_den: 1,
            preset: 1, backend: 2, threads: 2, artifacts: 2, scene: 1,
            algo: 13, block: 16, overlap: 2, pel: 1, search: 1,
        }
    }

    fn image(n: usize) -> Vec<u8> {
        let mut data = vec![128; 96 * 66 * 3 / 2];
        for y in 0..66 {
            for x in 0..96 {
                data[y*96+x] = if (x + 96 - n*2 % 96) % 96 < 32 { 180 } else { 40 };
            }
        }
        data
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn known_translation_quality_compares_upstream_and_experimental(){
        use crate::benchmark_quality::{Quality,translation_pixel};
        let c=Config{target_num:48,artifacts:0,scene:0,..config()};
        let mut baseline=AmbientSvp::new(c).unwrap();
        let mut experimental=AmbientSvp::new(c).unwrap();
        experimental.enable_experimental_motion().unwrap();
        let (w,h)=(c.width,c.height);
        let make=|n:u64|{
            let mut raw=vec![128;(w*h*3/2) as usize];
            for y in 0..h{for x in 0..w{raw[(y*w+x) as usize]=translation_pixel(w,x,y,n*4);}}
            raw
        };
        let a=experimental.builder.build(&make(0)).unwrap();
        let b=experimental.builder.build(&make(1)).unwrap();
        let header=experimental.analyser.vector_header();
        let gpu_packet=experimental.gpu.as_mut().unwrap().experimental_motion(
            &experimental.builder,&a,&b,&header,None,false).unwrap();
        let cpu_packet=baseline.analyser.analyse(&a,&b).unwrap();
        // Inspect the exact first pair before synthesis. A field difference
        // identifies motion estimation error independently of the smoother.
        use svpflow_core::metadata::{self,VectorRecord};
        let header_bytes:Vec<u8>=header.iter().flat_map(|x|x.to_le_bytes()).collect();
        let VectorRecord::Ready(data)=metadata::vector_data(&header_bytes)else{panic!("invalid translation header");};
        let cpu_field=metadata::decode_vectors(&cpu_packet,data.flags,data.grid,3).unwrap();
        let gpu_field=metadata::decode_vectors(&gpu_packet,data.flags,data.grid,3).unwrap();
        for (name,cpu,gpu) in [
            ("previous",cpu_field.previous.unwrap(),gpu_field.previous.unwrap()),
            ("current",cpu_field.current.unwrap(),gpu_field.current.unwrap())
        ]{
            assert_eq!(cpu.len(),gpu.len());
            let mismatched=cpu.iter().zip(&gpu).filter(|(a,b)|a.dx!=b.dx||a.dy!=b.dy).count();
            let score_mismatch=cpu.iter().zip(&gpu).filter(|(a,b)|a.score!=b.score).count();
            let luma_mismatch=cpu.iter().zip(&gpu).filter(|(a,b)|a.luma!=b.luma).count();
            let histogram=|field:&[metadata::DecodedVector]|{
                let mut counts=std::collections::BTreeMap::new();
                for v in field{*counts.entry((v.dx,v.dy)).or_insert(0usize)+=1;}
                counts
            };
            println!("translation field {name}: vectors={} motion_mismatch={mismatched} score_mismatch={score_mismatch} luma_mismatch={luma_mismatch} CPU={:?} GPU={:?}",
                cpu.len(),histogram(&cpu),histogram(&gpu));
            assert_eq!(mismatched+score_mismatch+luma_mismatch,0,"exact translation field {name} regressed");
        }
        let mut out=vec![0;baseline.frame_len()];
        let count=8u32;
        let run=|engine:&mut AmbientSvp,out:&mut [u8]|{
            let mut q=Quality::default();
            let mut index=0u64;
            let mut last=None;
            let mut observe=|pts:i64,out:&[u8]|{
                assert!(last.is_none_or(|p|pts>p));last=Some(pts);
                q.observe(out,w,h,index,count);index+=1;
            };
            for n in 0..count{
                engine.push(&make(u64::from(n)),i64::from(n)*1_000_000/24).unwrap();
                while let Some(pts)=engine.receive(out,false).unwrap(){observe(pts,out);}
            }
            while let Some(pts)=engine.receive(out,true).unwrap(){observe(pts,out);}
            assert_eq!(index,2*u64::from(count));
            assert_eq!(q.frames,u64::from(count-1));
            assert_eq!(engine.stats.backend,2);
            assert_eq!(engine.stats.bypass_reason,0);
            q
        };
        let cpu=run(&mut baseline,&mut out);
        let gpu=run(&mut experimental,&mut out);
        assert_eq!(experimental.experimental_motion_stats(),(u64::from(count-1),0));
        assert_eq!(cpu.pixels,gpu.pixels);
        assert_eq!(cpu.nearest_squared,gpu.nearest_squared);
        // Both analysers now yield pixel-exact halfway images on this
        // specific deterministic fixture; keep that exact regression.
        assert_eq!(cpu.squared,0,"upstream translation reference changed");
        assert_eq!(gpu.squared,0,"experimental exact translation regressed");
        assert_eq!(gpu.absolute,0);
        assert!(gpu.squared<gpu.nearest_squared,"interpolation is worse than source-frame repetition");
        // Report objective quality relative to a known in-between image.
        // No assertion of upstream equivalence or superiority from one
        // synthetic clip; the production selection remains unchanged.
        println!("translation baseline CPU analysis psnr={:.3} mae={:.3} analysis_us={} nearest_source_psnr={:.3}",
            cpu.psnr(cpu.squared),cpu.absolute as f64/cpu.pixels as f64,baseline.stats.analysis_us,cpu.psnr(cpu.nearest_squared));
        println!("translation experimental GPU analysis psnr={:.3} mae={:.3} analysis_us={} nearest_source_psnr={:.3}",
            gpu.psnr(gpu.squared),gpu.absolute as f64/gpu.pixels as f64,experimental.stats.analysis_us,gpu.psnr(gpu.nearest_squared));
    }

    /// PSNR (dB) the parallel passes may stay below the causal wavefront on the quality matrix.
    const PARALLEL_PSNR_MARGIN: f64 = 1.0;

    #[test]
    #[ignore = "requires Vulkan"]
    fn translation_and_occlusion_quality_matrix(){
        use crate::benchmark_quality::{Quality,translation_pixel};
        // Keep the cases small for software Vulkan CI. The two motion
        // policies use the same synthesis, geometry, cadence and input.
        // These are diagnostic quality measurements, not a declaration
        // that all motion, occlusion or subpixel cases match upstream.
        for (name,dx,dy,pel,object) in [
            ("reverse-horizontal",-2,0,1,false),
            ("vertical",0,2,1,false),
            ("diagonal",2,-2,1,false),
            ("subpixel-grid",1,1,2,false),
            ("local-occluding-object",2,0,1,true),
        ]{
            let c=Config{target_num:48,artifacts:0,scene:0,pel,..config()};
            let (w,h)=(c.width,c.height);
            let count=5u32;
            let sample=|x:u32,y:u32,t:u64|{
                if object{
                    let left=20+t as i32*dx;
                    let local=x as i32-left;
                    if (0..28).contains(&local) && (20..46).contains(&y){
                        return 235-translation_pixel(w,local as u32,y-20,0)/2;
                    }
                    return translation_pixel(w,x,y,0)/2+16;
                }
                let sx=(i64::from(x)+i64::from(dx)*t as i64).rem_euclid(i64::from(w)) as u32;
                let sy=(i64::from(y)+i64::from(dy)*t as i64).rem_euclid(i64::from(h)) as u32;
                translation_pixel(w,sx,sy,0)
            };
            let make=|n:u32|{
                let mut raw=vec![128;(w*h*3/2) as usize];
                for y in 0..h{for x in 0..w{raw[(y*w+x) as usize]=sample(x,y,2*u64::from(n));}}
                raw
            };
            // 0 upstream CPU analyser, 1 causal wavefront, 2 parallel passes (player option).
            let run=|mode:u8|{
                let experimental=mode!=0;
                let mut engine=AmbientSvp::new(c).unwrap();
                if experimental{
                    if mode==1{engine.enable_experimental_motion().unwrap();}else{engine.enable_gpu_motion().unwrap();}
                    let a=engine.builder.build(&make(0)).unwrap();
                    let b=engine.builder.build(&make(1)).unwrap();
                    engine.gpu.as_mut().unwrap().experimental_motion(
                        &engine.builder,&a,&b,&engine.analyser.vector_header(),None,mode==2).unwrap();
                }
                let mut q=Quality::default();
                let mut index=0u64;
                let mut last=None;
                let mut output=vec![0;engine.frame_len()];
                let mut observe=|pts:i64,out:&[u8]|{
                    assert!(last.is_none_or(|p|pts>p),"{name}: nonmonotonic PTS");
                    last=Some(pts);
                    q.observe_with(out,w,h,index,count,sample);
                    index+=1;
                };
                for n in 0..count{
                    engine.push(&make(n),i64::from(n)*1_000_000/24).unwrap();
                    while let Some(pts)=engine.receive(&mut output,false).unwrap(){observe(pts,&output);}
                }
                while let Some(pts)=engine.receive(&mut output,true).unwrap(){observe(pts,&output);}
                assert_eq!(index,2*u64::from(count),"{name}: wrong cadence");
                assert_eq!(q.frames,u64::from(count-1));
                assert_eq!(engine.stats.backend,2,"{name}: GPU synthesis fallback");
                assert_eq!(engine.stats.bypass_reason,0,"{name}: bypass");
                if experimental{
                    assert_eq!(engine.experimental_motion_stats(),(u64::from(count-1),0),"{name}: analyser fallback");
                }
                (q,engine.stats.analysis_us)
            };
            let (cpu,ct)=run(0);
            let (gpu,gt)=run(1);
            let (passes,pt)=run(2);
            // The parallel passes: no worse than repeating source frames, and within a margin of
            // the wavefront on these deterministic cases.
            assert!(passes.squared<passes.nearest_squared,"{name}: parallel passes worse than nearest source");
            println!("quality matrix {name} pel={pel} parallel_psnr={:.3} parallel_mae={:.3} parallel_analysis_us={pt}",
                passes.psnr(passes.squared),passes.absolute as f64/passes.pixels as f64);
            assert!(passes.psnr(passes.squared)+PARALLEL_PSNR_MARGIN>=gpu.psnr(gpu.squared).min(60.0),"{name}: parallel passes PSNR");
            assert_eq!(cpu.pixels,gpu.pixels);
            assert_eq!(cpu.nearest_squared,gpu.nearest_squared);
            // Protect the observed quality of all five deterministic cases.
            // Permit a small margin for GPU synthesis rounding, not a
            // degradation to repeated source frames or below CPU quality.
            if name=="reverse-horizontal"{
                assert_eq!(gpu.squared,0,"{name}: exact translation regressed");
            }else{
                let (min_psnr,max_mae)=match name{
                    "vertical"=>(34.5,2.8),
                    "diagonal"=>(43.3,0.8),
                    "subpixel-grid"=>(39.2,1.7),
                    "local-occluding-object"=>(25.6,4.7),
                    _=>unreachable!(),
                };
                assert!(gpu.psnr(gpu.squared)>=min_psnr,"{name}: PSNR regression");
                assert!(gpu.absolute as f64/gpu.pixels as f64<=max_mae,"{name}: MAE regression");
            }
            assert!(gpu.squared<gpu.nearest_squared,"{name}: interpolation worse than nearest source");
            println!("quality matrix {name} pel={pel} cpu_psnr={:.3} gpu_psnr={:.3} cpu_mae={:.3} gpu_mae={:.3} nearest_psnr={:.3} cpu_analysis_us={ct} gpu_analysis_us={gt}",
                cpu.psnr(cpu.squared),gpu.psnr(gpu.squared),cpu.absolute as f64/cpu.pixels as f64,
                gpu.absolute as f64/gpu.pixels as f64,gpu.psnr(gpu.nearest_squared));
        }
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn experimental_hierarchical_motion_reaches_streaming_synthesis(){
        let c=Config{target_num:60,..config()};
        let mut engine=AmbientSvp::new(c).unwrap();
        assert_eq!(engine.experimental_motion_stats(),(0,0));
        assert!(!engine.experimental_motion);
        engine.enable_experimental_motion().unwrap();
        // Warm the motion pipelines before measuring streaming watchdogs.
        // The benchmark itself does not hide initialization cost.
        let a=engine.builder.build(&image(0)).unwrap();
        let b=engine.builder.build(&image(1)).unwrap();
        engine.gpu.as_mut().unwrap().experimental_motion(&engine.builder,&a,&b,&engine.analyser.vector_header(),None,false).unwrap();
        let mut out=vec![0;engine.frame_len()];
        let mut count=0;
        let mut previous=None;
        for n in 0..6{
            engine.push(&image(n),n as i64*1_000_000/24).unwrap();
            while let Some(pts)=engine.receive(&mut out,false).unwrap(){
                assert!(previous.is_none_or(|p|pts>p));previous=Some(pts);count+=1;
            }
        }
        while let Some(pts)=engine.receive(&mut out,true).unwrap(){
            assert!(previous.is_none_or(|p|pts>p));previous=Some(pts);count+=1;
        }
        assert_eq!(count,15);
        assert_eq!(engine.experimental_motion_stats(),(5,0));
        assert_eq!(engine.stats.backend,2);
        assert_eq!(engine.stats.bypass_reason,0);
        assert!(engine.stats.interpolated_frames>0);
    }

    /// Push one picture, then take every output the engine offers (the adapters' order).
    fn run_timeline(engine: &mut AmbientSvp, frames: std::ops::Range<usize>, origin: i64,
                    out: &mut Vec<(i64, Vec<u8>)>, enable_at: Option<usize>) {
        let mut picture = vec![0; engine.frame_len()];
        for n in frames {
            if enable_at == Some(n) { engine.enable_parallel().unwrap(); }
            engine.push(&image(n), origin + n as i64 * 1_000_000 / 24).unwrap();
            while let Some(pts) = engine.receive(&mut picture, false).unwrap() { out.push((pts, picture.clone())); }
        }
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn parallel_analysis_matches_serial_output_across_seek_and_eof() {
        for algo in [13, 23] {
            for enable_at in [Some(0), Some(5)] {
                let c = Config { algo, ..config() };
                let mut serial = AmbientSvp::new(c).unwrap();
                let mut parallel = AmbientSvp::new(c).unwrap();
                if enable_at == Some(0) { parallel.enable_parallel().unwrap(); }
                let (mut a, mut b) = (Vec::new(), Vec::new());
                let mut picture = vec![0; serial.frame_len()];
                for (origin, frames) in [(0, 0..12), (9_000_000, 20..30)] {
                    serial.reset().unwrap();
                    parallel.reset().unwrap();
                    run_timeline(&mut serial, frames.clone(), origin, &mut a, None);
                    run_timeline(&mut parallel, frames.clone(), origin, &mut b,
                        enable_at.filter(|&n| n != 0 && origin == 0));
                    while let Some(pts) = serial.receive(&mut picture, true).unwrap() { a.push((pts, picture.clone())); }
                    while let Some(pts) = parallel.receive(&mut picture, true).unwrap() { b.push((pts, picture.clone())); }
                }
                assert!(parallel.parallel.is_some(), "algo {algo}: parallel analysis must stay on");
                assert_eq!(parallel.stats.bypass_reason, 0);
                assert_eq!(serial.stats.bypass_reason, 0);
                assert_eq!(a.len(), b.len(), "algo {algo} enable {enable_at:?}");
                for (n, (x, y)) in a.iter().zip(&b).enumerate() {
                    assert_eq!(x.0, y.0, "algo {algo}: timestamp {n}");
                    assert!(x.1 == y.1, "algo {algo} enable {enable_at:?}: picture {n} differs");
                }
                assert_eq!(parallel.stats.input_frames, serial.stats.input_frames);
                assert!(parallel.stats.analysis_us > 0);
            }
        }
    }

    fn stripe_hints(motion: i32) -> Vec<codec_vectors::Hint> {
        let mut out = Vec::new();
        for y in (8..66).step_by(16) {
            for x in (8..96).step_by(16) {
                out.push(codec_vectors::Hint { x, y, w: 16, h: 16, motion_x: -motion * 4, motion_y: 0,
                    motion_scale: 4, source: -1 });
            }
        }
        out
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn codec_vectors_drive_serial_and_parallel_engines() {
        for parallel in [false, true] {
            let c = Config { block: 16, overlap: 1, ..config() };
            let mut engine = AmbientSvp::new(c).unwrap();
            if parallel { engine.enable_parallel().unwrap(); }
            let before = CODEC_VECTOR_PAIRS.load(std::sync::atomic::Ordering::Relaxed);
            let mut picture = vec![0; engine.frame_len()];
            let mut outputs = 0;
            for n in 0..10 {
                let pts = n as i64 * 1_000_000 / 24;
                // The stripes move 2 px per picture; the first picture has no reference.
                if n > 0 { engine.set_hints(pts, stripe_hints(2)); }
                // Stale vectors for another picture are never used.
                engine.set_hints(pts + 1, stripe_hints(9));
                if n > 0 { engine.set_hints(pts, stripe_hints(2)); }
                engine.push(&image(n), pts).unwrap();
                while engine.receive(&mut picture, false).unwrap().is_some() { outputs += 1; }
            }
            while engine.receive(&mut picture, true).unwrap().is_some() { outputs += 1; }
            assert_eq!(engine.stats.bypass_reason, 0, "parallel {parallel}");
            assert_eq!(outputs, 50, "parallel {parallel}");
            assert!(engine.stats.interpolated_frames > 0);
            assert!(CODEC_VECTOR_PAIRS.load(std::sync::atomic::Ordering::Relaxed) >= before + 9, "parallel {parallel}");
        }
    }

    #[test]
    fn scene_field_packs_frame_mode_and_blend() {
        assert!(super::scene_field_valid(3));
        assert!(super::scene_field_valid(2 | 2 << SCENE_FRAME_MODE_SHIFT | SCENE_BLEND_BIT));
        assert!(!super::scene_field_valid(4));
        assert!(!super::scene_field_valid(3 << SCENE_FRAME_MODE_SHIFT));
        assert!(!super::scene_field_valid(1 << 17));
        // Former values keep uniform mode without blending.
        assert_eq!(super::scene_frame_mode(&Config { scene: 2, ..config() }), (0, false));
        let two = Config { scene: 2 | 2 << SCENE_FRAME_MODE_SHIFT | SCENE_BLEND_BIT, ..config() };
        assert_eq!(super::scene_frame_mode(&two), (2, true));
        // "2m" below twice the source rate (24 -> 30) would be rejected upstream: it runs as "1m".
        assert_eq!(super::scene_frame_mode(&Config { target_num: 30, ..two }), (1, true));
        // From 2× to ~2.1× "2m" would synthesize (almost) nothing: also "1m" there.
        assert_eq!(super::scene_frame_mode(&Config { target_num: 48, ..two }), (1, true));
        assert_eq!(super::scene_frame_mode(&Config { target_num: 50, ..two }), (1, true));
        assert_eq!(super::scene_frame_mode(&Config { target_num: 60, ..two }), (2, true));
    }

    /// Reference table for adapters/svp_frame_mode.h (tests/svp_frame_mode_test.c):
    /// `cargo test --lib -- --ignored frame_mode_reference_table --nocapture`.
    #[test]
    #[ignore = "prints the C reference table"]
    fn frame_mode_reference_table() {
        use svpflow_core::smooth_engine::Rates;
        use svpflow_core::smooth_options::{Options, SourceInfo};
        for (src_num, src_den, dst) in [(24000u32, 1001u32, 60u32), (24, 1, 60), (25, 1, 50), (30, 1, 60), (24, 1, 120), (24000, 1001, 30), (25, 1, 60), (50, 1, 60)] {
            for mode in [1i32, 2] {
                let json = format!("{{rate:{{abs:true,num:{dst},den:1}},scene:{{mode:{mode}}}}}");
                let value = svpflow_core::params::parse(json.as_bytes()).unwrap();
                let params = Options::from_value(&value, 0).expect("reference options parse").reference();
                let source = SourceInfo { fps_num: i64::from(src_num), fps_den: i64::from(src_den), width: 64, height: 64 };
                let rates = Rates::new(&params, &source);
                let phases: Vec<String> = (0..12).map(|f| {
                    let step = rates.step(&params, f);
                    format!("{{{},{}}}", step.raw, step.phase)
                }).collect();
                println!("{{{src_num},{src_den},{dst},{mode},{{{}}}}},", phases.join(","));
            }
        }
    }

    #[test]
    fn frame_modes_keep_the_output_cadence() {
        // Every mode emits the same target ticks; only how many are synthesized differs.
        let mut interpolated = Vec::new();
        for (mode, target) in [(0, 60), (1, 60), (2, 60), (2, 30), (1, 30)] {
            let scene = 2 | mode << SCENE_FRAME_MODE_SHIFT | if mode == 1 { SCENE_BLEND_BIT } else { 0 };
            let mut engine = AmbientSvp::new(Config { backend: 1, scene, target_num: target, ..config() })
                .unwrap_or_else(|e| panic!("mode {mode} at {target}: {e}"));
            let mut out = vec![0; engine.frame_len()];
            let mut count = 0;
            for n in 0..8 {
                engine.push(&image(n), n as i64 * 1_000_000 / 24).unwrap();
                while engine.receive(&mut out, false).unwrap().is_some() { count += 1; }
            }
            while engine.receive(&mut out, true).unwrap().is_some() { count += 1; }
            assert_eq!(count, if target == 60 { 20 } else { 10 }, "mode {mode} at {target}");
            assert_eq!(engine.stats.bypass_reason, 0, "mode {mode} at {target}");
            if target == 60 { interpolated.push(engine.stats.interpolated_frames); }
        }
        // Fewer synthesized pictures from uniform to "2m".
        assert!(interpolated[0] >= interpolated[1] && interpolated[1] >= interpolated[2], "{interpolated:?}");
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn gpu_motion_starts_mid_stream_and_accepts_the_adaptive_preset() {
        // Adaptive preset: accepted (its levels only concern the CPU search); parallel excluded.
        let mut adaptive = AmbientSvp::new(Config { preset: ADAPTIVE_PRESET, ..config() }).unwrap();
        adaptive.enable_gpu_motion().unwrap();
        assert!(adaptive.enable_parallel().is_err());
        let mut parallel = AmbientSvp::new(config()).unwrap();
        parallel.enable_parallel().unwrap();
        assert!(parallel.enable_gpu_motion().is_err());
        let mut cpu = AmbientSvp::new(Config { backend: 1, ..config() }).unwrap();
        assert!(cpu.enable_gpu_motion().is_err());
        // Switched on after three pictures of the CPU search: the GPU takes over the next pairs.
        let mut engine = AmbientSvp::new(Config { target_num: 60, ..config() }).unwrap();
        let a = engine.builder.build(&image(0)).unwrap();
        let b = engine.builder.build(&image(1)).unwrap();
        engine.gpu.as_mut().unwrap().experimental_motion(&engine.builder, &a, &b, &engine.analyser.vector_header(), None, true).unwrap();
        let mut out = vec![0; engine.frame_len()];
        let mut count = 0;
        for n in 0..8 {
            if n == 3 { engine.enable_gpu_motion().unwrap(); }
            engine.push(&image(n), n as i64 * 1_000_000 / 24).unwrap();
            while engine.receive(&mut out, false).unwrap().is_some() { count += 1; }
        }
        while engine.receive(&mut out, true).unwrap().is_some() { count += 1; }
        assert_eq!(count, 20);
        assert_eq!(engine.experimental_motion_stats(), (5, 0));
        assert_eq!(engine.stats.backend, 2);
        assert_eq!(engine.stats.bypass_reason, 0);
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn parallel_analysis_refuses_cpu_synthesis() {
        let mut cpu = AmbientSvp::new(Config { backend: 1, ..config() }).unwrap();
        assert!(cpu.enable_parallel().is_err());
        assert!(cpu.parallel.is_none());
    }

    #[test]
    #[ignore = "requires hardware Vulkan"]
    fn dual_output_matches_single_and_drops_prefetch_on_seek() {
        let mut pipelined = AmbientSvp::new(config()).unwrap();
        let mut serial = AmbientSvp::new(config()).unwrap();
        serial.disable_prefetch = true;
        let mut a = vec![0; pipelined.frame_len()];
        let mut b = a.clone();
        let mut saw_prefetch = false;
        for origin in [0, 9_000_000] {
            pipelined.reset().unwrap();
            serial.reset().unwrap();
            assert!(pipelined.prefetched.is_none());
            'feed: for n in 0..16 {
                let input = image(n);
                let pts = origin + n as i64 * 1_000_000 / 24;
                pipelined.push(&input, pts).unwrap();
                serial.push(&input, pts).unwrap();
                loop {
                    let ap = pipelined.receive_visit(|data| a.copy_from_slice(data), false).unwrap();
                    let bp = serial.receive(&mut b, false).unwrap();
                    assert_eq!(ap, bp);
                    if ap.is_none() { break; }
                    assert_eq!(a, b, "different output at {ap:?}");
                    if pipelined.prefetched.is_some() {
                        saw_prefetch = true;
                        // Seek with an already computed but not delivered frame.
                        if origin == 0 { break 'feed; }
                    }
                }
            }
            if origin != 0 {
                loop {
                    let ap = pipelined.receive_visit(|data| a.copy_from_slice(data), true).unwrap();
                    let bp = serial.receive(&mut b, true).unwrap();
                    assert_eq!(ap, bp);
                    if ap.is_none() { break; }
                    assert_eq!(a, b);
                }
            }
            assert_eq!(pipelined.stats.backend, 2);
            assert_eq!(serial.stats.backend, 2);
            assert_eq!(pipelined.stats.bypass_reason, 0);
        }
        assert!(saw_prefetch, "test must exercise two in-flight jobs");
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn adjacent_ready_source_pairs_match_serial_output() {
        let c = Config { target_num: 36, ..config() };
        let mut fast = AmbientSvp::new(c).unwrap();
        let mut serial = AmbientSvp::new(c).unwrap();
        serial.disable_prefetch = true;
        let mut a=vec![0;fast.frame_len()];
        let mut b=a.clone();
        let mut observed=false;
        for origin in [0,9_000_000] {
            fast.reset().unwrap();
            serial.reset().unwrap();
            for batch in 0..3 {
                // Both adjacent pairs must have arrived before scheduling.
                for n in batch*4..(batch+1)*4 {
                    let input=image(n);
                    let pts=origin+n as i64*1_000_000/24;
                    fast.push(&input,pts).unwrap();
                    serial.push(&input,pts).unwrap();
                }
                loop {
                    let ap=fast.receive_visit(|data|a.copy_from_slice(data),false).unwrap();
                    let bp=serial.receive(&mut b,false).unwrap();
                    assert_eq!(ap,bp);
                    if ap.is_none(){break;}
                    assert_eq!(a,b,"cross-pair {ap:?}");
                }
                observed|=fast.gpu.as_ref().unwrap().cross_pair_submissions>0;
            }
            loop {
                let ap=fast.receive(&mut a,true).unwrap();
                let bp=serial.receive(&mut b,true).unwrap();
                assert_eq!(ap,bp);
                if ap.is_none(){break;}
                assert_eq!(a,b);
            }
            assert_eq!(fast.stats.backend,2);
            assert_eq!(fast.stats.bypass_reason,0);
        }
        assert!(observed,"test must exercise adjacent source pairs");
    }

    // Exercise full-sized synthesis rather than only testing texture copies.
    // The test drives the GPU directly so host software Vulkan timing does
    // not trip the realtime playback overload watchdog.
    #[test]
    #[ignore = "requires Vulkan"]
    fn hd_synthesis_preserves_both_chroma_halves_across_reuse() {
        use svpflow_core::smooth_engine::Output;
        let c = Config { width: 1280, height: 720, target_num: 72,
            block: 32, overlap: 1, artifacts: 0, scene: 3, ..config() };
        let mut engine = AmbientSvp::new(c).unwrap();
        let (w,h) = (c.width as usize,c.height as usize);
        let luma = w*h;
        let input = |shift: usize, cycle: u8| {
            let mut raw = vec![0; luma*3/2];
            for y in 0..h {
                for x in 0..w {
                    raw[y*w+x] = if (x + w - shift) % 128 < 64 { 180 } else { 72 };
                }
            }
            for y in 0..h/2 {
                let (u,v) = if y<h/4 {(80+cycle*8,180-cycle*8)} else {(176-cycle*8,88+cycle*8)};
                let row=y*w/2;
                raw[luma+row..luma+row+w/2].fill(u);
                raw[luma*5/4+row..luma*5/4+row+w/2].fill(v);
            }
            raw
        };
        let a = input(0,0);
        let b = input(2,0);
        let sa=engine.builder.build(&a).unwrap();
        let sb=engine.builder.build(&b).unwrap();
        let vectors=engine.pool.install(||engine.analyser.analyse(&sa,&sb)).unwrap();
        engine.smoother.set_vectors(0,Arc::new(vectors));
        let Output::Gpu(first)=engine.smoother.prepare_gpu(1) else {panic!("expected first synthetic frame");};
        let Output::Gpu(second)=engine.smoother.prepare_gpu(2) else {panic!("expected second synthetic frame");};
        assert_eq!(first.n,0);
        assert_eq!(second.n,0);
        let gpu=engine.gpu.as_mut().expect("Vulkan adapter");
        let mut out_a=vec![0;luma*3/2];
        let mut out_b=out_a.clone();
        let mut serial=out_a.clone();
        for cycle in 0..3u8 {
            let a=input(0,cycle);
            let b=input(2,cycle);
            gpu.clear_sources();
            gpu.render_pair(&first,&second,[&a,&b],[&a,&b],|data|out_a.copy_from_slice(data)).unwrap();
            gpu.finish_prefetched(|data|out_b.copy_from_slice(data)).unwrap();
            for (job,out) in [(&first,&out_a),(&second,&out_b)] {
                gpu.render(job,&a,&b,|data|serial.copy_from_slice(data)).unwrap();
                assert_eq!(out,&serial,"pipelined output differs from serial, cycle {cycle}");
                for (plane,base) in [(1,luma),(2,luma*5/4)] {
                    for row in 16..h/2-16 {
                        // Motion/cubic taps near the central color edge are
                        // deliberately excluded. All other rows are constant.
                        if row.abs_diff(h/4)<16 {continue;}
                        let expected = a[base+row*w/2];
                        for &actual in &out[base+row*w/2+16..base+(row+1)*w/2-16] {
                            assert!(actual.abs_diff(expected)<=4,
                                "cycle {cycle}, plane {plane}, row {row}: {actual} vs {expected}");
                        }
                    }
                }
            }
        }
    }

    #[test]
    #[ignore = "requires Vulkan"]
    fn complete_output_overwrite_matches_clear_on_unaligned_planes() {
        for (width,height) in [(66u32,66u32),(130,98)] {
            let c = Config { width, height, block: 16, ..config() };
            let mut fast = AmbientSvp::new(c).unwrap();
            let mut reference = AmbientSvp::new(c).unwrap();
            reference.gpu.as_mut().unwrap().force_clear_output = true;
            fast.disable_prefetch = true;
            reference.disable_prefetch = true;
            let mut a = vec![0; fast.frame_len()];
            let mut b = a.clone();
            for origin in [0, 9_000_000] {
                fast.reset().unwrap();
                reference.reset().unwrap();
                for n in 0..12usize {
                    let luma = (width * height) as usize;
                    let mut data = vec![0; fast.frame_len()];
                    for y in 0..height as usize {
                        for x in 0..width as usize {
                            data[y*width as usize+x] = if (x + width as usize - n*2 % width as usize) % (width as usize) < 24 { 180 } else { 40 };
                        }
                    }
                    data[luma..luma*5/4].fill(96 + n as u8);
                    data[luma*5/4..].fill(160 - n as u8);
                    let pts = origin + n as i64 * 1_000_000 / 24;
                    fast.push(&data,pts).unwrap();
                    reference.push(&data,pts).unwrap();
                    loop {
                        let ap=fast.receive(&mut a,false).unwrap();
                        let bp=reference.receive(&mut b,false).unwrap();
                        assert_eq!(ap,bp);
                        if ap.is_none() { break; }
                        assert_eq!(a,b,"unaligned {width}x{height}, {ap:?}");
                    }
                }
                loop {
                    let ap=fast.receive(&mut a,true).unwrap();
                    let bp=reference.receive(&mut b,true).unwrap();
                    assert_eq!(ap,bp);
                    if ap.is_none() { break; }
                    assert_eq!(a,b);
                }
                assert_eq!(fast.stats.backend,2);
                assert_eq!(reference.stats.backend,2);
                assert_eq!(fast.stats.bypass_reason,0);
                assert_eq!(reference.stats.bypass_reason,0);
                assert!(fast.stats.interpolated_frames > 0);
            }
        }
    }

    #[test]
    #[ignore = "requires hardware Vulkan with optional 16-bit normalized textures"]
    fn compact_motion_fields_match_float_fields() {
        let c = config();
        let mut compact = AmbientSvp::new(c).unwrap();
        let mut float = AmbientSvp::new(c).unwrap();
        if !compact.gpu.as_ref().is_some_and(|gpu| gpu.uses_compact_fields()) {
            eprintln!("SKIP: device does not support compact fields");
            return;
        }
        float.gpu = Some(gpu::Gpu::new_with_compact_fields(c.width, c.height, false).unwrap());
        compact.disable_prefetch = true;
        float.disable_prefetch = true;
        let mut a = vec![0; compact.frame_len()];
        let mut b = a.clone();
        let mut compared = 0;
        for n in 0..16 {
            let input = image(n);
            let pts = n as i64 * 1_000_000 / 24;
            compact.push(&input, pts).unwrap();
            float.push(&input, pts).unwrap();
            loop {
                let ap = compact.receive(&mut a, false).unwrap();
                let bp = float.receive(&mut b, false).unwrap();
                assert_eq!(ap, bp);
                if ap.is_none() { break; }
                assert_eq!(compact.stats.backend,2,"compact synthesis fell back at {ap:?}");
                assert_eq!(float.stats.backend,2,"float synthesis fell back at {bp:?}");
                assert_eq!(compact.stats.bypass_reason,0,"compact synthesis bypass at {ap:?}");
                assert_eq!(float.stats.bypass_reason,0,"float synthesis bypass at {bp:?}");
                // Keep exact equality, but print a useful compact diagnostic
                // instead of dumping the complete I420 pictures into logs.
                if a!=b{
                    let differences=a.iter().zip(&b).enumerate().filter(|(_, (a,b))|a!=b);
                    let count=differences.clone().count();
                    let first=differences.take(8).map(|(i,(a,b))|(i,*a,*b)).collect::<Vec<_>>();
                    panic!("compact field changed {count} pixels at {ap:?}; first differences: {first:?}");
                }
                compared += 1;
            }
        }
        assert!(compared > 30);
        assert!(compact.stats.interpolated_frames > 0);
        assert_eq!(compact.stats.backend, 2);
        assert_eq!(float.stats.backend, 2);
        assert_eq!(compact.stats.bypass_reason, 0);
        assert_eq!(float.stats.bypass_reason, 0);
    }

}

#[cfg(test)]
mod adaptive_tests {
    use super::*;
    fn config(preset: u32) -> Config {
        Config {
            abi: AMBIENTSVP_ABI, width: 96, height: 96,
            source_num: 24, source_den: 1, target_num: 60, target_den: 1,
            preset, backend: 1, threads: 2, artifacts: 0, scene: 0,
            algo: 0, block: 0, overlap: 0, pel: 0, search: 0,
        }
    }

    #[test]
    fn startup_cost_is_no_overload_verdict() {
        let mut s = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        // 2 s of 24 fps source (rounded up).
        let grace = s.startup_inputs();
        assert!((48..=49).contains(&grace));
        let len = s.frame_len();
        let slow = |dst: &mut [u8]| {
            std::thread::sleep(std::time::Duration::from_millis(550));
            dst.fill(90);
            Ok(())
        };
        // Pipeline/shader setup makes the first inputs far slower than the 500 ms ceiling.
        s.push_filled(0, slow).unwrap();
        s.push_filled(1_000_000 / 24, slow).unwrap();
        assert_eq!(s.stats().bypass_reason, 0);
        for n in 2..grace as i64 {
            s.push(&vec![90; len], n * 1_000_000 / 24).unwrap();
            let mut out = vec![0; len];
            while s.receive(&mut out, false).unwrap().is_some() {}
        }
        assert_eq!(s.stats().bypass_reason, 0);
        // After the grace the existing ceiling applies unchanged.
        s.push_filled(grace as i64 * 1_000_000 / 24, slow).unwrap();
        assert_eq!(s.stats().bypass_reason, 1);
    }

    #[test]
    fn output_visitor_matches_slice_through_seek_bypass_and_eof() {
        let mut direct = AmbientSvp::new(config(1)).unwrap();
        let mut normal = AmbientSvp::new(config(1)).unwrap();
        let mut out_a = vec![0; direct.frame_len()];
        let mut out_b = out_a.clone();
        let len = out_a.len();
        for (origin, bypass) in [(0, false), (9_000_000, true)] {
            direct.reset().unwrap();
            normal.reset().unwrap();
            assert!(!direct.ready(false));
            for n in 0..12 {
                let pts = origin + n * 1_000_000 / 24;
                let data = vec![80 + n as u8; len];
                direct.push(&data,pts).unwrap();
                normal.push(&data,pts).unwrap();
                if bypass && n == 4 { direct.bypass(3); normal.bypass(3); }
                loop {
                    let ready = direct.ready(false);
                    let mut calls = 0;
                    let a = direct.receive_visit(|data| { calls += 1; out_a.copy_from_slice(data); }, false).unwrap();
                    let b = normal.receive(&mut out_b,false).unwrap();
                    assert_eq!(a,b);
                    assert_eq!(calls,usize::from(a.is_some()));
                    assert!(ready || a.is_none());
                    if a.is_none() { break; }
                    assert_eq!(out_a,out_b);
                }
            }
            loop {
                let ready = direct.ready(true);
                let mut calls = 0;
                let a = direct.receive_visit(|data| { calls += 1; out_a.copy_from_slice(data); },true).unwrap();
                let b = normal.receive(&mut out_b,true).unwrap();
                assert_eq!(a,b);
                assert_eq!(calls,usize::from(a.is_some()));
                assert!(ready || a.is_none());
                if a.is_none() { break; }
                assert_eq!(out_a,out_b);
            }
            assert_eq!(direct.stats.interpolated_frames,normal.stats.interpolated_frames);
            assert_eq!(direct.stats.output_frames,normal.stats.output_frames);
        }
    }

    #[test]
    fn direct_fill_validates_before_callback_and_matches_normal_push() {
        let mut direct = AmbientSvp::new(config(1)).unwrap();
        let mut normal = AmbientSvp::new(config(1)).unwrap();
        let mut out_a = vec![0; direct.frame_len()];
        let mut out_b = out_a.clone();
        let len = out_a.len();
        assert_eq!(direct.push_filled(100, |_| Err(-1)), Err(-1));
        assert!(direct.origin.is_none());
        for n in 0..12 {
            let pts = n * 1_000_000 / 24;
            let data = vec![80 + n as u8; len];
            direct.push_filled(pts, |out| { out.copy_from_slice(&data); Ok(()) }).unwrap();
            normal.push(&data, pts).unwrap();
            assert_eq!(direct.push_filled(pts + 9_000_000, |_| panic!("invalid timing called writer")), Err(-3));
            loop {
                let a = direct.receive(&mut out_a, false).unwrap();
                let b = normal.receive(&mut out_b, false).unwrap();
                assert_eq!(a,b);
                if a.is_none() { break; }
                assert_eq!(out_a,out_b);
            }
        }
        loop {
            let a = direct.receive(&mut out_a, true).unwrap();
            let b = normal.receive(&mut out_b, true).unwrap();
            assert_eq!(a,b);
            if a.is_none() { break; }
            assert_eq!(out_a,out_b);
        }
        assert_eq!(direct.push_filled(0, |_| panic!("EOF called writer")), Err(-1));
    }

    #[test]
    fn adaptive_levels_preserve_header_and_stop_at_a_bounded_floor() {
        let mut engine = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        let header = engine.analyser.vector_header();
        for level in 1..=MAX_ADAPTIVE_LEVEL {
            assert!(engine.reduce_analysis_effort());
            assert_eq!(engine.adaptive_level, level);
            assert_eq!(header, engine.analyser.vector_header());
        }
        assert!(!engine.reduce_analysis_effort());
        engine.reset().unwrap();
        assert_eq!(engine.adaptive_level, MAX_ADAPTIVE_LEVEL);
        engine.bypass(1);
        assert!(!engine.reduce_analysis_effort());
        let mut fixed = AmbientSvp::new(config(1)).unwrap();
        assert!(!fixed.reduce_analysis_effort());
    }

    #[test]
    fn adaptive_recovery_returns_one_level_and_stops_after_oscillation() {
        let mut engine = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        let header = engine.analyser.vector_header();
        // Nothing to restore at the most expensive level, nor for fixed presets.
        assert!(!engine.restore_analysis_effort());
        assert!(!AmbientSvp::new(config(2)).unwrap().restore_analysis_effort());
        assert!(engine.reduce_analysis_effort());
        assert!(engine.reduce_analysis_effort());
        assert_eq!(engine.adaptive_level, 2);
        assert!(engine.restore_analysis_effort());
        assert_eq!(engine.adaptive_level, 1);
        assert_eq!(header, engine.analyser.vector_header());
        // Overload during probation: level 2 becomes the ceiling for this session.
        assert!(engine.reduce_analysis_effort());
        assert_eq!((engine.adaptive_level, engine.adaptive_ceiling), (2, 2));
        assert!(!engine.restore_analysis_effort());
        // A flush keeps the learned ceiling, and a bypass stops all changes.
        engine.reset().unwrap();
        assert!(!engine.restore_analysis_effort());
        let mut other = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        assert!(other.reduce_analysis_effort());
        other.bypass(1);
        assert!(!other.restore_analysis_effort());
    }

    #[test]
    fn adaptive_recovery_after_probation_keeps_retrying() {
        let mut engine = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        assert!(engine.reduce_analysis_effort());
        assert!(engine.restore_analysis_effort());
        engine.recovery_probation = None; // probation elapsed without overload
        assert!(engine.reduce_analysis_effort());
        assert_eq!(engine.adaptive_ceiling, 0);
        assert!(engine.restore_analysis_effort());
        assert_eq!(engine.adaptive_level, 0);
    }

    #[test]
    fn adaptive_analysis_changes_keep_output_timeline_and_reset() {
        let mut engine = AmbientSvp::new(config(ADAPTIVE_PRESET)).unwrap();
        let mut out = vec![0; engine.frame_len()];
        for origin in [0, 3_000_000] {
            engine.reset().unwrap();
            let mut pts = Vec::new();
            for n in 0..12 {
                let mut input = vec![128; engine.frame_len()];
                for y in 0..96 {
                    for x in 0..96 {
                        input[y*96+x] = if (x + 96 - n*2 % 96) % 96 < 32 { 180 } else { 40 };
                    }
                }
                if origin == 0 && (n == 4 || n == 8) { assert!(engine.reduce_analysis_effort()); }
                engine.push(&input, origin + n as i64 * 1_000_000 / 24).unwrap();
                while let Some(p) = engine.receive(&mut out, false).unwrap() { pts.push(p); }
            }
            while let Some(p) = engine.receive(&mut out, true).unwrap() { pts.push(p); }
            assert_eq!(pts.len(), 30);
            for (n,p) in pts.iter().enumerate() { assert_eq!(*p, origin + n as i64 * 1_000_000 / 60); }
            assert_eq!(engine.stats.bypass_reason, 0);
        }
    }
}

#[cfg(test)]
mod settled_tests {
    use super::*;

    fn moving(c: &Config, n: u32) -> Vec<u8> {
        let (w, h) = (c.width, c.height);
        let mut raw = vec![128u8; (w * h * 3 / 2) as usize];
        for y in 0..h { for x in 0..w { raw[(y * w + x) as usize] = (((x + n * 2) * 7 + y * 3) % 251) as u8; } }
        raw
    }

    #[test]
    fn primed_handoff_never_replays_source_timestamps() {
        for (target,algo) in [(48,13),(60,13),(60,23)] {
            let c = Config {
                abi: AMBIENTSVP_ABI, width: 96, height: 66,
                source_num: 24, source_den: 1, target_num: target, target_den: 1,
                preset: 1, backend: 1, threads: 1, artifacts: 0, scene: 0,
                algo, block: 16, overlap: 1, pel: 1, search: 1,
            };
            let mut engine = AmbientSvp::new(c).unwrap();
            let origin = 9_000_000;
            let source_pts = |n: u32| origin + i64::from(n)*1_000_000/24;
            for n in 0..3 {
                engine.prime_source(&moving(&c,n),source_pts(n)).unwrap();
            }
            assert_eq!(engine.stats().output_frames,0);
            let floor = source_pts(2);
            engine.claim_primed(Some(floor),source_pts(3)).unwrap();
            assert_eq!(engine.input,3);
            assert_eq!(engine.stats().input_frames,0);
            assert_eq!(engine.stats().output_frames,0);
            let mut out = vec![0;engine.frame_len()];
            let mut last = floor;
            let mut emitted = 0;
            for n in 3..20 {
                engine.push(&moving(&c,n),source_pts(n)).unwrap();
                while let Some(pts)=engine.receive(&mut out,false).unwrap() {
                    assert!(pts>last,"duplicate or backwards output {pts} <= {last}");
                    if emitted==0 {
                        let first_tick=(1..20i64).map(|k|origin+k*1_000_000/i64::from(target))
                            .find(|pts|*pts>floor).unwrap();
                        assert_eq!(pts,first_tick);
                    }
                    last=pts;emitted+=1;
                }
            }
            assert!(emitted>10);
            // A missed source while the worker was busy must not replay old
            // history, even if the current timestamp itself looks valid.
            let mut stale=AmbientSvp::new(c).unwrap();
            for n in 0..3 {stale.prime_source(&moving(&c,n),source_pts(n)).unwrap();}
            stale.claim_primed(Some(source_pts(3)),source_pts(4)).unwrap();
            assert_eq!(stale.input,0);
            assert!(stale.frames.is_empty());
            let mut first=None;
            for n in 4..8 {
                stale.push(&moving(&c,n),source_pts(n)).unwrap();
                while let Some(pts)=stale.receive(&mut out,false).unwrap() { if first.is_none(){first=Some(pts);} }
            }
            assert_eq!(first,Some(source_pts(4)));
        }
    }

    #[test]
    fn static_source_settles_without_claiming_novel_pixels() {
        let c = Config {
            abi: AMBIENTSVP_ABI, width: 96, height: 66,
            source_num: 24, source_den: 1, target_num: 48, target_den: 1,
            preset: 1, backend: 1, threads: 1, artifacts: 0, scene: 0,
            algo: 13, block: 16, overlap: 1, pel: 1, search: 1,
        };
        let mut engine = AmbientSvp::new(c).unwrap();
        let source = vec![128u8; engine.frame_len()];
        let mut out = vec![0; engine.frame_len()];
        for n in 0..96i64 {
            engine.push(&source,n*1_000_000/24).unwrap();
            while engine.receive(&mut out,false).unwrap().is_some() {}
        }
        assert_eq!(engine.stats().interpolated_frames,0);
        assert!(engine.settled());
        engine.reset().unwrap();
        assert!(!engine.settled());
        for n in 0..30i64 {
            engine.push(&source,n*1_000_000/24).unwrap();
            while engine.receive(&mut out,false).unwrap().is_some() {}
        }
        assert!(engine.settled());
    }

    #[test]
    fn settles_after_the_setup_window_and_clears_on_reset_and_bypass() {
        let c = Config {
            abi: AMBIENTSVP_ABI, width: 96, height: 66,
            source_num: 24, source_den: 1, target_num: 48, target_den: 1,
            preset: 1, backend: 1, threads: 1, artifacts: 0, scene: 0,
            algo: 13, block: 16, overlap: 1, pel: 1, search: 1,
        };
        let mut engine = AmbientSvp::new(c).unwrap();
        let mut out = vec![0; engine.frame_len()];
        let mut first_settled = None;
        for n in 0..96u32 {
            engine.push(&moving(&c, n), n as i64 * 1_000_000 / 24).unwrap();
            while engine.receive(&mut out, false).unwrap().is_some() {}
            if engine.settled() && first_settled.is_none() { first_settled = Some(n); }
            // The setup second never counts.
            if n < 24 { assert!(!engine.settled(), "settled during setup at input {n}"); }
        }
        let first = first_settled.expect("engine never settled");
        assert!(first >= 47, "settled before the second full source-second: {first}");
        assert_eq!(unsafe { ambient_svp_settled(&engine) }, 1);
        engine.reset().unwrap();
        assert!(!engine.settled());
        for n in 0..30u32 {
            engine.push(&moving(&c, n), n as i64 * 1_000_000 / 24).unwrap();
            while engine.receive(&mut out, false).unwrap().is_some() {}
        }
        assert!(engine.settled(), "a warm engine settles again one source-second after reset");
        engine.bypass(1);
        assert!(!engine.settled());
        assert_eq!(unsafe { ambient_svp_settled(std::ptr::null()) }, -1);
    }
}
