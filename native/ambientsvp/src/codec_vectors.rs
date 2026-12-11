//! Optional motion analysis seeded by the decoder's own motion vectors ("codec vectors",
//! adapter option `codecmv=1`). A software H.264 decoder can export the vectors it decoded
//! (FFmpeg `flags2=+export_mvs`): one per macroblock partition, pointing into the reference
//! picture. They are not the "true" motion SVP needs (encoders pick what compresses best,
//! B-frame references span more than one picture), but they are a strong starting point. So
//! instead of the full hierarchical search, every block (after a 3x3 median of the codec
//! vectors) tests only a few candidates with the exact upstream block cost: zero, the codec
//! vector at one, half and a third of its length and the previous pair's vector; the opposite
//! direction only tests the mirrored winner and zero. No refinement: about five block costs
//! per block instead of a search, at the price of the search's precision. The packet is the
//! same upstream vector packet the smoother always gets.
//!
//! Without usable vectors (intra pictures, a decoder that exports none, too little coverage)
//! `analyse` fails and the caller uses the upstream analyser for that pair, as before.
use crate::motion::{Candidate, SuperLevel};
use crate::motion_packet::{FinalVector, PacketLayout};
use crate::motion_select::Choice;
use rayon::prelude::*;
use svpflow1_vs::{SuperBuilder, SuperFrame};

/// One decoded motion vector (FFmpeg AVMotionVector, past references only are used).
#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Hint {
    /// Centre of the block in the decoded picture.
    pub x: i32,
    pub y: i32,
    pub w: i32,
    pub h: i32,
    /// Displacement into the reference picture: src = dst + motion / scale.
    pub motion_x: i32,
    pub motion_y: i32,
    pub motion_scale: i32,
    /// Negative: past reference (used); positive: future reference (ignored).
    pub source: i32,
}

/// The previous pair's fields, the temporal candidates of the next pair (pel units).
#[derive(Default)]
pub struct History {
    previous: Vec<[i32; 2]>,
    current: Vec<[i32; 2]>,
}

/// Predictor cells of this size in pixels.
const CELL: i32 = 4;
/// Less coverage than this (cells with a past-reference vector): use the upstream search.
const MIN_COVERAGE_PERCENT: usize = 25;

#[derive(Clone, Copy)]
struct Grid { w: u32, h: u32, sx: u32, sy: u32, bw: u32, bh: u32 }
impl Grid {
    fn new(w: u32, h: u32, bw: u32, bh: u32, ox: u32, oy: u32) -> Option<Self> {
        if w < bw || h < bh || ox >= bw || oy >= bh { return None; }
        let (sx, sy) = (bw - ox, bh - oy);
        Some(Self { w: (w - ox) / sx, h: (h - oy) / sy, sx, sy, bw, bh })
    }
    fn count(self) -> usize { (self.w * self.h) as usize }
    fn origin(self, i: usize) -> (u32, u32) { (i as u32 % self.w * self.sx, i as u32 / self.w * self.sy) }
}

/// SAD of an N-wide block of `rows` rows; fixed widths unroll and vectorize (NEON uabd/uadalp).
#[inline]
fn sad_n<const N: usize>(a: &[u8], mut ao: usize, b: &[u8], mut bo: usize, pitch: usize, rows: usize) -> u32 {
    // Up to 32 rows of differences <= 255 fit the u16 lanes: one reduction per block.
    debug_assert!(rows <= 32);
    let mut lane = [0u16; N];
    for _ in 0..rows {
        let (x, y): (&[u8; N], &[u8; N]) = (a[ao..ao + N].try_into().unwrap(), b[bo..bo + N].try_into().unwrap());
        for i in 0..N { lane[i] += u16::from(x[i].abs_diff(y[i])); }
        ao += pitch;
        bo += pitch;
    }
    lane.iter().map(|&v| u32::from(v)).sum::<u32>()
}

/// Upstream block cost (luma SAD + 4 * chroma SAD) of `block` (on `src`) against `reference`
/// displaced by (dx, dy) in pel units; None outside the picture or above `limit`.
#[allow(clippy::too_many_arguments)]
fn block_cost(src: &SuperLevel<'_>, reference: &SuperLevel<'_>, x: u32, y: u32, bw: u32, bh: u32,
              dx: i32, dy: i32, limit: u32) -> Option<u32> {
    let pel = src.pel;
    let candidate = Candidate { x, y, dx, dy, width: bw, height: bh, reverse: false, satd: false };
    if !candidate.valid(src.width, src.height, pel) { return None; }
    let mut sums = [0u32; 3];
    for (plane, sum) in sums.iter_mut().enumerate() {
        let shift = usize::from(plane != 0);
        let (sx, sy) = ((x as usize) >> shift, (y as usize) >> shift);
        let (pdx, pdy) = (dx >> shift, dy >> shift);
        let rx = (sx as i64 + i64::from(pdx).div_euclid(i64::from(pel))) as usize;
        let ry = (sy as i64 + i64::from(pdy).div_euclid(i64::from(pel))) as usize;
        let phase = pdx.rem_euclid(pel as i32) as u32 + pdy.rem_euclid(pel as i32) as u32 * pel;
        let (w, h) = ((bw as usize) >> shift, (bh as usize) >> shift);
        let (a, abase, pitch) = src.plane(plane, 0);
        let (b, bbase, _) = reference.plane(plane, phase);
        let (ao, bo) = (abase + sy * pitch + sx, bbase + ry * pitch + rx);
        *sum = match w {
            4 => sad_n::<4>(a, ao, b, bo, pitch, h),
            8 => sad_n::<8>(a, ao, b, bo, pitch, h),
            16 => sad_n::<16>(a, ao, b, bo, pitch, h),
            32 => sad_n::<32>(a, ao, b, bo, pitch, h),
            _ => return None,
        };
        // Luma first: a candidate already worse than the best stops here.
        if plane == 0 && *sum > limit { return None; }
    }
    Some(sums[0] + 4 * (sums[1] + sums[2]))
}

/// Codec predictor per block (pel units), None where no past-reference vector covers it.
fn predictors(hints: &[Hint], width: u32, height: u32, pel: i32, grid: Grid) -> Option<Vec<Option<[i32; 2]>>> {
    let (cw, ch) = ((width as i32 + CELL - 1) / CELL, (height as i32 + CELL - 1) / CELL);
    let mut cells = vec![(0i64, 0i64, 0u32); (cw * ch) as usize];
    for hint in hints.iter().filter(|h| h.source < 0 && h.motion_scale > 0 && h.w > 0 && h.h > 0) {
        let vx = i64::from(hint.motion_x) * i64::from(pel);
        let vy = i64::from(hint.motion_y) * i64::from(pel);
        let scale = i64::from(hint.motion_scale);
        let (vx, vy) = ((vx + vx.signum() * scale / 2) / scale, (vy + vy.signum() * scale / 2) / scale);
        let (x0, y0) = ((hint.x - hint.w / 2).max(0) / CELL, (hint.y - hint.h / 2).max(0) / CELL);
        let (x1, y1) = (((hint.x + hint.w / 2).min(width as i32) + CELL - 1) / CELL,
                        ((hint.y + hint.h / 2).min(height as i32) + CELL - 1) / CELL);
        for cy in y0..y1.min(ch) {
            for cx in x0..x1.min(cw) {
                let cell = &mut cells[(cy * cw + cx) as usize];
                cell.0 += vx; cell.1 += vy; cell.2 += 1;
            }
        }
    }
    let covered = cells.iter().filter(|c| c.2 > 0).count();
    if covered * 100 < cells.len() * MIN_COVERAGE_PERCENT { return None; }
    Some((0..grid.count()).map(|i| {
        let (x, y) = grid.origin(i);
        let (x0, y0) = (x as i32 / CELL, y as i32 / CELL);
        let (x1, y1) = ((x + grid.bw) as i32 / CELL, (y + grid.bh) as i32 / CELL);
        let (mut sx, mut sy, mut n) = (0i64, 0i64, 0i64);
        for cy in y0..y1.min(ch) {
            for cx in x0..x1.min(cw) {
                let cell = cells[(cy * cw + cx) as usize];
                if cell.2 > 0 { sx += cell.0 / i64::from(cell.2); sy += cell.1 / i64::from(cell.2); n += 1; }
            }
        }
        (n > 0).then(|| [(sx / n) as i32, (sy / n) as i32])
    }).collect())
}

struct Field { choices: Vec<Choice> }

fn choice(dx: i32, dy: i32, sad: u32, cost: u32) -> Choice {
    Choice { dx, dy, sad: sad as i32, cost: cost.min(i32::MAX as u32) as i32, raw_sad: -1, winner: 0 }
}

/// Best of `candidates` by cost (SAD + smoothness penalty against `anchor`); zero always tried.
#[allow(clippy::too_many_arguments)]
fn best_of(src: &SuperLevel<'_>, reference: &SuperLevel<'_>, grid: Grid, x: u32, y: u32,
           candidates: &[[i32; 2]], anchor: Option<[i32; 2]>, pel: i32, refine: bool) -> Choice {
    let lambda = (grid.bw * grid.bh / 32).max(1);
    let penalty = |v: [i32; 2]| anchor.map_or(0, |a| ((v[0] - a[0]).unsigned_abs() + (v[1] - a[1]).unsigned_abs())
        * lambda / pel as u32);
    let mut best: Option<Choice> = None;
    let mut tried = [[i32::MIN; 2]; 24];
    let mut count = 0usize;
    let mut test = |v: [i32; 2], best: &mut Option<Choice>| {
        if tried[..count].contains(&v) { return; }
        if count < tried.len() { tried[count] = v; count += 1; }
        let limit = best.map_or(u32::MAX, |b| b.cost.max(0) as u32);
        let Some(sad) = block_cost(src, reference, x, y, grid.bw, grid.bh, v[0], v[1], limit) else { return };
        let cost = sad.saturating_add(penalty(v));
        if best.is_none_or(|b| (cost as i32) < b.cost) { *best = Some(choice(v[0], v[1], sad, cost)); }
    };
    test([0, 0], &mut best);
    for &v in candidates { test(v, &mut best); }
    // Refine around the winner: whole pixels, then the finest subpixel step.
    for step in [pel, 1].into_iter().filter(|&s| s > 0 && refine) {
        for _ in 0..2 {
            let Some(centre) = best else { break };
            let before = (centre.dx, centre.dy);
            // Small diamond: the codec vector is already close.
            for (ox, oy) in [(-1, 0), (1, 0), (0, -1), (0, 1)] {
                test([centre.dx + ox * step, centre.dy + oy * step], &mut best);
            }
            if best.is_some_and(|b| (b.dx, b.dy) == before) { break; }
        }
        if step == 1 { break; }
    }
    best.unwrap_or(choice(0, 0, 0, 0))
}

fn scaled(v: [i32; 2], num: i32, den: i32) -> [i32; 2] { [v[0] * num / den, v[1] * num / den] }

/// Componentwise 3x3 median of the block predictors (codec vectors are noisy per partition).
fn median_filtered(codec: &[Option<[i32; 2]>], grid: Grid) -> Vec<Option<[i32; 2]>> {
    (0..grid.count()).map(|i| {
        let (bx, by) = ((i as u32 % grid.w) as i64, (i as u32 / grid.w) as i64);
        let mut xs = [0i32; 9];
        let mut ys = [0i32; 9];
        let mut n = 0;
        for oy in -1..=1i64 {
            for ox in -1..=1i64 {
                let (nx, ny) = (bx + ox, by + oy);
                if nx < 0 || ny < 0 || nx >= grid.w as i64 || ny >= grid.h as i64 { continue; }
                if let Some(v) = codec[(ny * grid.w as i64 + nx) as usize] { xs[n] = v[0]; ys[n] = v[1]; n += 1; }
            }
        }
        if n == 0 { return None; }
        xs[..n].sort_unstable();
        ys[..n].sort_unstable();
        Some([xs[n / 2], ys[n / 2]])
    }).collect()
}

/// Blocks on `src` searched in `reference` among a few candidates only, with the exact
/// upstream cost: the codec vector (at 1, 1/2 and 1/3 of its length, as B-frame references
/// span up to three pictures), the previous pair's vector, the mirrored opposite field and zero.
#[allow(clippy::too_many_arguments)]
fn field(src: &SuperLevel<'_>, reference: &SuperLevel<'_>, grid: Grid, pel: i32,
         codec: &[Option<[i32; 2]>], temporal: Option<&[[i32; 2]]>, mirrored: Option<&[Choice]>) -> Field {
    let choices = (0..grid.count()).into_par_iter().map(|i| {
        let (x, y) = grid.origin(i);
        let mut candidates = Vec::with_capacity(5);
        if let Some(m) = mirrored {
            candidates.push([-m[i].dx, -m[i].dy]);
        } else {
            if let Some(p) = codec[i] { candidates.extend([p, scaled(p, 1, 2), scaled(p, 1, 3)]); }
            if let Some(t) = temporal { candidates.push(t[i]); }
        }
        best_of(src, reference, grid, x, y, &candidates, None, pel, false)
    }).collect();
    Field { choices }
}

/// Upstream vector packet for the pair (`older`, `newer`) from the codec vectors of `newer`.
pub fn analyse(builder: &SuperBuilder, header: &[i32], older: &SuperFrame, newer: &SuperFrame,
               hints: &[Hint], history: &mut Option<History>) -> Result<Vec<u8>, String> {
    let layout = PacketLayout::from_header(header)?;
    if header[1] != 3 { return Err("codec vectors need bidirectional fields".into()); }
    let grid = Grid::new(header[7] as u32, header[8] as u32, header[2] as u32, header[3] as u32,
        header[9] as u32, header[10] as u32).ok_or("unsupported block grid")?;
    if grid.count() != layout.count() || grid.w != header[11] as u32 || grid.h != header[12] as u32 {
        return Err("block grid mismatch".into());
    }
    let a = SuperLevel::new(builder, older, 0).ok_or("invalid older level")?;
    let b = SuperLevel::new(builder, newer, 0).ok_or("invalid newer level")?;
    let pel = a.pel as i32;
    let codec = predictors(hints, a.width, a.height, pel, grid).ok_or("too few codec vectors")?;
    let history_ok = history.as_ref().filter(|h| h.previous.len() == grid.count() && h.current.len() == grid.count());
    // previous region: blocks on the newer picture pointing into the older one (the codec's
    // own direction); current region: blocks on the older picture pointing into the newer one.
    let codec = median_filtered(&codec, grid);
    let backward = field(&b, &a, grid, pel, &codec, history_ok.map(|h| h.previous.as_slice()), None);
    let forward = field(&a, &b, grid, pel, &codec, None, Some(&backward.choices));
    let finish = |f: &Field, level: &SuperLevel<'_>| -> Result<Vec<FinalVector>, String> {
        f.choices.iter().enumerate().map(|(i, &choice)| {
            let (x, y) = grid.origin(i);
            Ok(FinalVector { choice, luma: level.block_luma(x, y, grid.bw, grid.bh).ok_or("invalid block")? })
        }).collect()
    };
    let packet = layout.pack(Some(&finish(&backward, &b)?), &finish(&forward, &a)?)?;
    *history = Some(History {
        previous: backward.choices.iter().map(|c| [c.dx, c.dy]).collect(),
        current: forward.choices.iter().map(|c| [c.dx, c.dy]).collect(),
    });
    Ok(packet)
}

#[cfg(test)]
mod tests {
    use super::*;
    use svpflow1_vs::Analyser;

    fn picture(w: usize, h: usize, shift: i32) -> Vec<u8> {
        let mut data = vec![128u8; w * h * 3 / 2];
        for y in 0..h {
            for x in 0..w {
                let sx = (x as i32 - shift).rem_euclid(w as i32) as usize;
                data[y * w + x] = ((sx * 7 + y * 3) % 200 + (sx / 9 % 2) * 40) as u8;
            }
        }
        data
    }

    fn hints(w: i32, h: i32, motion: i32) -> Vec<Hint> {
        let mut out = Vec::new();
        for y in (8..h).step_by(16) {
            for x in (8..w).step_by(16) {
                // The picture moved right by `motion`: its source lies to the left.
                out.push(Hint { x, y, w: 16, h: 16, motion_x: -motion * 4, motion_y: 0, motion_scale: 4, source: -1 });
            }
        }
        out
    }

    #[test]
    fn codec_seeded_fields_find_a_known_translation_and_pack_for_the_smoother() {
        for pel in [1, 2] {
            let (w, h) = (128usize, 96usize);
            let builder = SuperBuilder::new(w as i32, h as i32, pel).unwrap();
            let analyser = Analyser::with_options(&builder, "{block:{w:16,h:16,overlap:0},vectors:3,fast:0}").unwrap();
            let header = analyser.vector_header();
            let older = builder.build(&picture(w, h, 0)).unwrap();
            let newer = builder.build(&picture(w, h, 6)).unwrap();
            let mut history = None;
            let packet = analyse(&builder, &header, &older, &newer, &hints(w as i32, h as i32, 6), &mut history).unwrap();
            assert!(!packet.is_empty());
            let history = history.unwrap();
            // Interior blocks (away from the wrapped edge) recover exactly -6 / +6 pixels.
            let interior = |field: &[[i32; 2]], expect: i32| field.iter().enumerate().filter(|(i, _)| {
                let x = (*i as u32 % (w as u32 / 16)) * 16;
                x >= 16 && x + 32 <= w as u32
            }).all(|(_, v)| *v == [expect * pel, 0]);
            assert!(interior(&history.previous, -6), "pel {pel}: backward {:?}", history.previous);
            assert!(interior(&history.current, 6), "pel {pel}: forward {:?}", history.current);
            // The smoother accepts the packet.
            let mut smoother = crate::smoother::Smoother::new(w as i32, h as i32, 24, 1, 100,
                "{rate:{abs:true,num:60,den:1},algo:13,gpu:false}", &header).unwrap();
            smoother.set_vectors(0, std::sync::Arc::new(packet));
        }
    }

    #[test]
    fn without_enough_codec_vectors_the_caller_falls_back() {
        let (w, h) = (128usize, 96usize);
        let builder = SuperBuilder::new(w as i32, h as i32, 1).unwrap();
        let analyser = Analyser::with_options(&builder, "{block:{w:16,h:16,overlap:0},vectors:3,fast:0}").unwrap();
        let frame = builder.build(&picture(w, h, 0)).unwrap();
        let mut history = None;
        // Intra picture: no vectors. Future-only references: ignored.
        assert!(analyse(&builder, &analyser.vector_header(), &frame, &frame, &[], &mut history).is_err());
        let future: Vec<Hint> = hints(w as i32, h as i32, 2).into_iter().map(|h| Hint { source: 1, ..h }).collect();
        assert!(analyse(&builder, &analyser.vector_header(), &frame, &frame, &future, &mut history).is_err());
        assert!(history.is_none());
    }
}

#[cfg(test)]
mod bench {
    use super::*;
    use svpflow1_vs::Analyser;
    /// Rough cost against the upstream search (prints, never fails): `cargo test --release
    /// codec_vectors::bench -- --ignored --nocapture`.
    #[test]
    #[ignore = "benchmark"]
    fn hd_codec_seeded_analysis_against_upstream_search() {
        let (w, h) = (1920usize, 1080usize);
        let picture = |shift: usize| {
            let mut d = vec![128u8; w * h * 3 / 2];
            for y in 0..h { for x in 0..w { d[y * w + x] = (((x + w - shift) * 13 ^ y * 7) % 251) as u8; } }
            d
        };
        let pool = rayon::ThreadPoolBuilder::new().num_threads(3).build().unwrap();
        // Preset-like, and the heavy own profile seen on a Shield (block 8, pel 4, search 3).
        for (block, overlap, pel, search) in [(8, 0, 1, ""), (16, 2, 1, ""),
            (8, 0, 4, ",main:{search:{type:4,distance:4,coarse:{distance:4,trymany:true}}}")] {
            let builder = SuperBuilder::new(w as i32, h as i32, pel).unwrap();
            let analyser = Analyser::with_options(&builder,
                &format!("{{block:{{w:{block},h:{block},overlap:{overlap}}},vectors:3{search},fast:0}}")).unwrap();
            let (a, b) = (builder.build(&picture(0)).unwrap(), builder.build(&picture(4)).unwrap());
            let hints: Vec<Hint> = (0..h as i32 / 16).flat_map(|y| (0..w as i32 / 16).map(move |x| Hint {
                x: x * 16 + 8, y: y * 16 + 8, w: 16, h: 16, motion_x: -16, motion_y: 0, motion_scale: 4, source: -1 })).collect();
            let header = analyser.vector_header();
            let t = std::time::Instant::now();
            for _ in 0..3 { pool.install(|| analyser.analyse(&a, &b)).unwrap(); }
            let upstream = t.elapsed() / 3;
            let mut history = None;
            let t = std::time::Instant::now();
            for _ in 0..3 { pool.install(|| analyse(&builder, &header, &a, &b, &hints, &mut history)).unwrap(); }
            let codec = t.elapsed() / 3;
            println!("block {block} pel {pel} search {}: upstream {upstream:?} codec-seeded {codec:?}", !search.is_empty());
        }
    }
}
