//! Optional parallel analysis (`ambient_svp_set_parallel`, adapter option `parallel=1`).
//!
//! The synchronous engine runs the CPU motion search of a source pair and the (Vulkan)
//! synthesis of the pictures between pairs one after the other on the caller's thread, so
//! the CPU waits while the GPU renders and the GPU waits while the CPU searches. Here the
//! motion search runs on its own thread, one pair ahead: while the caller synthesizes the
//! pictures of pair n on the GPU, pair n+1 is analysed on the CPU (with the engine's worker
//! pool). A frame then costs about the longer of the two stages instead of their sum.
//!
//! Rules:
//! * The analyser thread owns the super-frame history; results come back strictly in input
//!   order with the input index, so vectors are set exactly as the synchronous path sets them.
//! * Every job carries a generation. `reset` bumps it; older results are dropped by the
//!   engine (their buffers are recycled), and the thread restarts its history on the first
//!   job of a new generation. A seek or bypass never applies vectors from before it.
//! * The thread is never joined on drop: it finishes the job it is running and exits when the
//!   job channel closes, so dropping the engine never waits for a running search.
use std::sync::{mpsc, Arc};
use std::time::Instant;
use svpflow1_vs::{Analyser, SuperBuilder, SuperFrame};
#[cfg(feature = "vulkan")]
use crate::codec_vectors::{Hint, History};
#[cfg(not(feature = "vulkan"))]
type Hint = u8;
#[cfg(not(feature = "vulkan"))]
type History = ();

enum Job {
    Frame { generation: u64, index: i32, data: Vec<u8>, repeated: bool, hints: Option<Vec<Hint>> },
    /// The adaptive preset changed the search effort; the vector layout is unchanged.
    Analyser(Analyser),
}

pub(crate) struct Done {
    /// False for a result of a generation before the last reset: only recycle its buffer.
    pub current: bool,
    pub index: i32,
    /// Vectors of the pair (index - 1, index); None for the first picture of a timeline.
    pub vectors: Result<Option<Arc<Vec<u8>>>, String>,
    pub data: Vec<u8>,
    pub cost_us: u64,
}

pub(crate) struct ParallelAnalysis {
    jobs: mpsc::Sender<Job>,
    done: mpsc::Receiver<(u64, i32, Result<Option<Arc<Vec<u8>>>, String>, Vec<u8>, u64)>,
    generation: u64,
    /// Jobs handed over whose result was not collected yet (any generation).
    pending: u32,
    /// Inputs of the current timeline whose vectors are known: every pair up to this index.
    analysed: i32,
    /// The thread ended (panic or closed channel): the caller must stop using this path.
    failed: bool,
}

impl ParallelAnalysis {
    /// `previous` continues an existing timeline (switching on after inputs were analysed
    /// synchronously): it is the super frame of input `analysed - 1`.
    pub fn new(builder: SuperBuilder, analyser: Analyser, pool: Arc<rayon::ThreadPool>,
               previous: Option<SuperFrame>, analysed: i32) -> Result<Self, String> {
        let (jobs, job_rx) = mpsc::channel::<Job>();
        let (done_tx, done) = mpsc::channel();
        std::thread::Builder::new().name("svp-analysis".into()).spawn(move || {
            let mut analyser = analyser;
            let mut previous = previous;
            let mut repeated_vectors: Option<Arc<Vec<u8>>> = None;
            #[cfg(feature = "vulkan")]
            let mut history: Option<History> = None;
            #[cfg(not(feature = "vulkan"))]
            let mut history: History = ();
            // Matches the first generation below, so a handed-over `previous` is kept.
            let mut generation = 1u64;
            while let Ok(job) = job_rx.recv() {
                match job {
                    Job::Analyser(next) => {
                        analyser = next;
                        repeated_vectors = None;
                    }
                    Job::Frame { generation: job_generation, index, data, repeated, hints } => {
                        if job_generation != generation {
                            generation = job_generation;
                            previous = None;
                            repeated_vectors = None;
                            #[cfg(feature = "vulkan")]
                            { history = None; }
                        }
                        let begin = Instant::now();
                        let vectors = (|| -> Result<Option<Arc<Vec<u8>>>, String> {
                            // Exact repeats share the previous super frame and the analysis of
                            // an identical pair, as in the synchronous engine.
                            if repeated && let Some(previous) = previous.as_ref() {
                                if repeated_vectors.is_none() {
                                    repeated_vectors = Some(Arc::new(pool.install(|| analyser.analyse(previous, previous))?));
                                }
                                return Ok(repeated_vectors.clone());
                            }
                            repeated_vectors = None;
                            let current = pool.install(|| builder.build(&data))?;
                            let vectors = match previous.as_ref() {
                                Some(previous) => Some(Arc::new(pool.install(|| crate::analyse_pair(
                                    &builder, &analyser, previous, &current, hints.as_deref(), &mut history))?)),
                                None => None,
                            };
                            previous = Some(current);
                            Ok(vectors)
                        })();
                        if vectors.is_err() { previous = None; }
                        let cost = begin.elapsed().as_micros() as u64;
                        if done_tx.send((job_generation, index, vectors, data, cost)).is_err() { break; }
                    }
                }
            }
        }).map_err(|e| e.to_string())?;
        Ok(Self { jobs, done, generation: 1, pending: 0, analysed, failed: false })
    }

    pub fn analysed(&self) -> i32 { self.analysed }
    pub fn pending(&self) -> u32 { self.pending }
    pub fn failed(&self) -> bool { self.failed }

    /// Analyse input `index`; on failure the buffer comes back for recycling.
    pub fn submit(&mut self, index: i32, data: Vec<u8>, repeated: bool, hints: Option<Vec<Hint>>) -> Result<(), Vec<u8>> {
        match self.jobs.send(Job::Frame { generation: self.generation, index, data, repeated, hints }) {
            Ok(()) => { self.pending += 1; Ok(()) }
            Err(mpsc::SendError(Job::Frame { data, .. })) => { self.failed = true; Err(data) }
            Err(_) => { self.failed = true; Err(Vec::new()) }
        }
    }

    pub fn set_analyser(&mut self, analyser: Analyser) {
        if self.jobs.send(Job::Analyser(analyser)).is_err() { self.failed = true; }
    }

    /// A new timeline: results still in flight are dropped when collected.
    pub fn reset(&mut self) {
        self.generation += 1;
        self.analysed = 0;
    }

    /// Next result, waiting for it with `block` while one is pending.
    pub fn poll(&mut self, block: bool) -> Option<Done> {
        if self.pending == 0 { return None; }
        let received = if block {
            self.done.recv().map_err(|_| mpsc::TryRecvError::Disconnected)
        } else {
            self.done.try_recv()
        };
        let (generation, index, vectors, data, cost_us) = match received {
            Ok(result) => result,
            Err(mpsc::TryRecvError::Empty) => return None,
            Err(mpsc::TryRecvError::Disconnected) => { self.failed = true; return None; }
        };
        self.pending -= 1;
        let current = generation == self.generation;
        if current && vectors.is_ok() { self.analysed = index + 1; }
        Some(Done { current, index, vectors, data, cost_us })
    }
}
