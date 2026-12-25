//! The first look at a seed, which nearly all of them do not survive. Slides a drawing over a coarse grid of estimated
//! heights. Strict points go first, for all places at once, so hopeless seeds cost very little.

use crate::noise::LANES;
use crate::program::Program;
use crate::terrain::Generator;
use crate::world::World;

/// How many grid cells the drawing can move to each side. Every second place is tried first.
pub const RANGE: i32 = 14;
/// The grid can just miss a peak.
const SLACK: i32 = 25;
const FADE: f32 = 50.0;
const SMALLEST_MOVE: i32 = 24;
const UNKNOWN: i32 = i32::MIN;

/// The sieve looks at every fourth cell of the grid, and the finer one for what is left at every second cell.
pub const SIEVE_STEP: i32 = 4;
pub const FINE_STEP: i32 = 2;
/// The last one looks at all of them.
pub const EXACT_STEP: i32 = 1;
/// How many cells they can look at, and about how many probes are enough for them.
pub const SIEVE_CELLS: usize = 512;
pub const FINE_CELLS: usize = 1536;
pub const EXACT_CELLS: usize = 1900;
const SIEVE_PROBES: usize = 45;
/// Heights that are more wrong than this are not worse anymore. Every fourth cell can miss more than every second one.
const SIEVE_FADE: f32 = 120.0;
const FINE_FADE: f32 = 60.0;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    Land,
    Sea,
    Mountains,
    Canyon,
    River,
    /// Biomes and structures, which are looked at later.
    Other,
}

/// One place that the drawing asks for something at.
#[derive(Clone, Debug)]
pub struct Probe {
    pub kind: Kind,
    /// The cells of the grid, when the drawing has not moved.
    pub middle: i32,
    pub left: i32,
    pub right: i32,
    /// The same three as blocks, exactly where they were drawn.
    pub places: [(i32, i32); 3],
    pub height: i32,
    /// How far the height may be off, including how far estimates are off.
    pub height_off: i32,
    pub depth: f32,
    pub required: bool,
    pub weight: f32,
}

impl Probe {
    /// How much it is like it was drawn, from 0 to 1. The sides only matter for rivers and canyons.
    #[inline(always)]
    fn rate(&self, middle: i32, sides: i32, sea: i32) -> f32 {
        let off = (1.0 - ((middle - self.height).abs() - self.height_off) as f32 / FADE).clamp(0.0, 1.0);
        match self.kind {
            Kind::River if middle < sea - 1 => if sides >= sea { 1.0 } else { 0.4 },
            Kind::River => (1.0 - (middle - sea) as f32 / 40.0).clamp(0.0, 0.7),
            Kind::Canyon => off * ((sides - middle) as f32 / (self.depth * 0.7).max(1.0)).clamp(0.0, 1.0),
            _ => off,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Sketch {
    pub origin_x: i32,
    pub origin_z: i32,
    pub columns: i32,
    pub rows: i32,
    pub step: i32,
    /// The required ones first, and those that rule out the most before the others.
    pub probes: Vec<Probe>,
}

impl Sketch {
    /// Whether the drawing stays on the grid wherever it moves. Nothing checks it after this.
    pub fn is_valid(&self) -> bool {
        let inside = |cell: i32| {
            let (x, z) = (cell % self.columns, cell / self.columns);
            cell >= 0 && (RANGE..self.columns - RANGE).contains(&x) && (RANGE..self.rows - RANGE).contains(&z)
        };
        self.columns > RANGE * 2 && self.rows > RANGE * 2 && self.step > 0
            && self.probes.iter().all(|probe| inside(probe.middle) && inside(probe.left) && inside(probe.right))
    }
}

impl Sketch {
    /// The probes for the graphics card, twelve numbers for each. Strict rivers and canyons are there twice, the first time
    /// without their sides and without a weight, so the sides are only looked at where the middle is right.
    pub fn words(&self) -> Vec<u32> {
        self.probes.iter().flat_map(|probe| {
            let words = |only_middle: bool| {
                [probe.kind as i32, probe.height, probe.height_off, i32::from(probe.required), probe.middle, probe.left, probe.right, i32::from(only_middle),
                    if only_middle { 0 } else { probe.weight.to_bits() as i32 }, probe.depth.to_bits() as i32, 0, 0].map(|number| number as u32)
            };
            let first = (probe.required && matches!(probe.kind, Kind::River | Kind::Canyon)).then(|| words(true));
            first.into_iter().chain([words(false)]).flatten()
        }).collect()
    }
}

/// A simpler drawing for the sieves, on a lattice that only has some cells of the grid.
pub struct Lattice {
    pub columns: i32,
    pub rows: i32,
    /// The block of the first cell, and how many blocks are between them.
    pub origin_x: i32,
    pub origin_z: i32,
    pub step: i32,
    /// What every place gets without looking.
    pub certain: f32,
    pub probes: Vec<LatticeProbe>,
}

/// The same as a [`Probe`], but between four cells of a lattice.
pub struct LatticeProbe {
    /// The first of those cells, and how far it is behind that, when the drawing is as far to the north and west as possible.
    pub cell: [i32; 2],
    pub part: [f32; 2],
    height: f32,
    height_off: f32,
    is_river: bool,
    /// All of them together are one.
    pub weight: f32,
    fade: f32,
    is_exact: bool,
}

impl LatticeProbe {
    /// How much a height is like the drawing. Much more forgiving than the real look if there are cells between the places,
    /// because the height can be a few hundred blocks away from where it should be. The sides of rivers and canyons can only
    /// make it worse.
    pub fn rate(&self, height: f32, sea: f32) -> f32 {
        if self.is_river {
            return if height < sea - 1.0 { 1.0 } else { (1.0 - (height - sea) / if self.is_exact { 40.0 } else { 96.0 }).clamp(0.0, 0.7) };
        }

        (1.0 - ((height - self.height).abs() - self.height_off) / self.fade).clamp(0.0, 1.0)
    }
}

impl Sketch {
    /// None if the drawing has nothing with a height, or needs more cells than that.
    pub fn lattice(&self, every_cell: i32, most_cells: usize) -> Option<Lattice> {
        let moves = RANGE * 2 / every_cell + 1;
        let known: Vec<&Probe> = self.probes.iter().filter(|probe| probe.kind != Kind::Other).collect();
        let is_exact = every_cell == EXACT_STEP;
        let every = if is_exact { 1 } else { (known.len() / SIEVE_PROBES).max(1) };
        let kept: Vec<&Probe> = known.into_iter().skip(every / 2).step_by(every).collect();
        let place = |probe: &Probe| (probe.middle % self.columns, probe.middle / self.columns);
        let ends = |axis: fn((i32, i32)) -> i32| {
            let all = kept.iter().map(|probe| axis(place(probe)));
            Some((all.clone().min()?, all.max()?))
        };
        let ((from_x, to_x), (from_z, to_z)) = (ends(|place| place.0)?, ends(|place| place.1)?);
        let size = |from: i32, to: i32| ((to - from + RANGE * 2 + every_cell - 1) / every_cell + 1).max(moves + 1);
        let (columns, rows) = (size(from_x, to_x), size(from_z, to_z));

        if (columns * rows) as usize > most_cells {
            return None;
        }

        // Everything without a height is fine everywhere until it is looked at.
        let (certain, all) = if is_exact {
            (self.probes.iter().filter(|probe| probe.kind == Kind::Other).map(|probe| probe.weight).sum(), 1.0)
        } else {
            (0.0, kept.iter().map(|probe| probe.weight).sum::<f32>())
        };
        // The cell before a probe and how far it is behind that, for the first move. The last cell has nothing after it.
        let split = |distance: i32, size: i32| {
            let cell = (distance / every_cell).min(size - 1 - moves);
            (cell, (distance - cell * every_cell) as f32 / every_cell as f32)
        };
        let fade = if every_cell == SIEVE_STEP { SIEVE_FADE } else if is_exact { FADE } else { FINE_FADE };
        let probes = kept.iter().map(|probe| {
            let (x, z) = place(probe);
            let ((x, part_x), (z, part_z)) = (split(x - from_x, columns), split(z - from_z, rows));
            LatticeProbe { cell: [x, z], part: [part_x, part_z], height: probe.height as f32, height_off: probe.height_off as f32, is_river: probe.kind == Kind::River, weight: probe.weight / all, fade, is_exact }
        }).collect();
        let block = |origin: i32, from: i32| origin + (from - RANGE) * self.step;
        Some(Lattice { columns, rows, origin_x: block(self.origin_x, from_x), origin_z: block(self.origin_z, from_z), step: self.step * every_cell, certain, probes })
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Match {
    pub seed: i64,
    pub move_x: i32,
    pub move_z: i32,
    pub score: f32,
}

/// Looks at one seed after another. Every thread has its own.
pub struct Scout<'a> {
    generator: &'a Generator,
    sketch: &'a Sketch,
    /// For estimates, or for real heights when there is no way to estimate them.
    world: World<'a>,
    heights: Vec<i32>,
    wanted: Vec<i32>,
    moves: Vec<(i32, f32)>,
}

impl<'a> Scout<'a> {
    pub fn new(generator: &'a Generator, sketch: &'a Sketch) -> Self {
        let program: &'a Program = if generator.can_estimate() { &generator.glimpse } else { &generator.program };
        Self {
            generator,
            sketch,
            world: World::new(program),
            heights: vec![UNKNOWN; (sketch.columns * sketch.rows) as usize],
            wanted: Vec::new(),
            moves: Vec::new(),
        }
    }

    /// `needed` is the lowest score that is interesting. A lenient look also accepts places that miss a strict point.
    pub fn look(&mut self, seed: i64, needed: f32, lenient: bool) -> Option<Match> {
        self.world.open(seed);
        self.heights.fill(UNKNOWN);
        self.moves.clear();
        let columns = self.sketch.columns;

        for z in (-RANGE..=RANGE).step_by(2) {
            self.moves.extend((-RANGE..=RANGE).step_by(2).map(|x| (z * columns + x, 0.0)));
        }

        let best = self.best_of_moves(needed, lenient)?;
        self.moves.clear();
        self.moves.push((best.0, 0.0));

        for z in -1..=1 {
            for x in -1..=1 {
                let next = best.0 + z * columns + x;

                if next != best.0 && self.move_x(next).abs() <= RANGE && self.move_z(next).abs() <= RANGE {
                    self.moves.push((next, 0.0));
                }
            }
        }

        let best = self.best_of_moves(needed, lenient).unwrap_or(best);
        let step = self.sketch.step;
        let found = self.settle((self.move_x(best.0) * step, self.move_z(best.0) * step), step / 2);
        (found.2 > needed).then_some(Match { seed, move_x: found.0, move_z: found.1, score: found.2 })
    }

    /// Only the first part of a look: the best place on the grid, two cells apart.
    pub fn rough(&mut self, seed: i64, needed: f32) -> Option<Match> {
        self.world.open(seed);
        self.heights.fill(UNKNOWN);
        self.moves.clear();
        let columns = self.sketch.columns;

        for z in (-RANGE..=RANGE).step_by(2) {
            self.moves.extend((-RANGE..=RANGE).step_by(2).map(|x| (z * columns + x, 0.0)));
        }

        let best = self.best_of_moves(needed, true)?;
        let step = self.sketch.step;
        Some(Match { seed, move_x: self.move_x(best.0) * step, move_z: self.move_z(best.0) * step, score: best.1 })
    }

    /// How many heights the last look had to calculate.
    pub fn asked(&self) -> usize {
        self.heights.iter().filter(|&&height| height != UNKNOWN).count()
    }

    /// The score of the drawing on the grid, after moving it by so many cells.
    pub fn score_on_grid(&mut self, seed: i64, x: i32, z: i32) -> f32 {
        self.world.open(seed);
        self.heights.fill(UNKNOWN);
        self.moves.clear();
        self.moves.push((z * self.sketch.columns + x, 0.0));
        self.best_of_moves(-1.0, true).map_or(0.0, |best| best.1)
    }

    /// Moves the drawing to where it fits best, from a place that the graphics card found.
    pub fn settle_from(&mut self, seed: i64, x: i32, z: i32) -> Match {
        self.world.open(seed);
        let (move_x, move_z, score) = self.settle((x, z), self.sketch.step);
        Match { seed, move_x, move_z, score }
    }

    /// Lets go of the grid, and moves the drawing in smaller and smaller steps to where it fits best.
    fn settle(&mut self, (x, z): (i32, i32), mut distance: i32) -> (i32, i32, f32) {
        let mut best = (x, z, 0.0);
        self.score_places(&[(x, z)], &mut best);

        while distance >= SMALLEST_MOVE {
            let (x, z, _) = best;
            let around: Vec<(i32, i32)> = (-1..=1).flat_map(|i| (-1..=1).map(move |j| (x + i * distance, z + j * distance))).filter(|&next| next != (x, z)).collect();
            self.score_places(&around, &mut best);
            distance /= 2;
        }

        best
    }

    /// Like the rough look, but at the exact places. Goes on with several moves at once, to use all lanes.
    fn score_places(&mut self, moves: &[(i32, i32)], best: &mut (i32, i32, f32)) {
        let sketch = self.sketch;
        let sea = self.generator.sea_level;

        for moves in moves.chunks(LANES) {
            let at = |lane: usize| moves[lane.min(moves.len() - 1)];
            let mut scores = [0.0; LANES];
            let mut left = 1.0;

            for probe in &sketch.probes {
                left -= probe.weight;

                if probe.kind == Kind::Other {
                    scores.iter_mut().for_each(|score| *score += probe.weight);
                    continue;
                }

                let sides = matches!(probe.kind, Kind::River | Kind::Canyon);
                let mut heights = [[0; LANES]; 3];

                for (heights, place) in heights.iter_mut().zip(probe.places).take(if sides { 3 } else { 1 }) {
                    let x = std::array::from_fn(|lane| place.0 + at(lane).0);
                    let z = std::array::from_fn(|lane| place.1 + at(lane).1);
                    *heights = self.estimate(&x, &z);
                }

                for (lane, score) in scores.iter_mut().enumerate() {
                    *score += probe.rate(heights[0][lane], heights[1][lane].max(heights[2][lane]), sea) * probe.weight;
                }

                if scores.iter().all(|score| score + left <= best.2) {
                    break;
                }
            }

            for (lane, &(x, z)) in moves.iter().enumerate() {
                if scores[lane] > best.2 {
                    *best = (x, z, scores[lane]);
                }
            }
        }
    }

    fn estimate(&mut self, x: &[i32; LANES], z: &[i32; LANES]) -> [i32; LANES] {
        if self.generator.can_estimate() {
            self.generator.estimates(&mut self.world, x, z)
        } else {
            std::array::from_fn(|lane| self.generator.height(&mut self.world, x[lane], z[lane]))
        }
    }

    fn move_z(&self, position: i32) -> i32 {
        (position + RANGE).div_euclid(self.sketch.columns)
    }

    fn move_x(&self, position: i32) -> i32 {
        position - self.move_z(position) * self.sketch.columns
    }

    /// Goes through the probes one by one, and drops places as soon as they cannot be good enough any more.
    fn best_of_moves(&mut self, needed: f32, lenient: bool) -> Option<(i32, f32)> {
        let sketch = self.sketch;
        let sea = self.generator.sea_level;
        let mut left = 1.0;

        for probe in &sketch.probes {
            left -= probe.weight;

            if probe.kind == Kind::Other {
                self.moves.iter_mut().for_each(|place| place.1 += probe.weight);
                continue;
            }

            self.calculate(probe.middle);

            if probe.required && !lenient {
                let heights = &self.heights;
                self.moves.retain(|place| fits(probe, heights[(probe.middle + place.0) as usize], sea));
            }

            if matches!(probe.kind, Kind::River | Kind::Canyon) {
                self.calculate(probe.left);
                self.calculate(probe.right);
            }

            let at = |cell: i32| self.heights[cell as usize];
            self.moves.retain_mut(|place| {
                let sides = if matches!(probe.kind, Kind::River | Kind::Canyon) { at(probe.left + place.0).max(at(probe.right + place.0)) } else { 0 };
                let rating = probe.rate(at(probe.middle + place.0), sides, sea);
                place.1 += rating * probe.weight;
                place.1 + left > needed
            });

            if self.moves.is_empty() {
                return None;
            }
        }

        self.moves.iter().copied().max_by(|a, b| a.1.total_cmp(&b.1))
    }

    /// Makes sure that the heights of a cell are known for all places that are left.
    fn calculate(&mut self, cell: i32) {
        self.wanted.clear();
        self.wanted.extend(self.moves.iter().map(|place| cell + place.0).filter(|&cell| self.heights[cell as usize] == UNKNOWN));

        let wanted = std::mem::take(&mut self.wanted);

        for cells in wanted.chunks(LANES) {
            let at = |lane: usize| cells[lane.min(cells.len() - 1)];
            let x = std::array::from_fn(|lane| self.sketch.origin_x + at(lane) % self.sketch.columns * self.sketch.step);
            let z = std::array::from_fn(|lane| self.sketch.origin_z + at(lane) / self.sketch.columns * self.sketch.step);
            let heights = self.estimate(&x, &z);
            cells.iter().zip(heights).for_each(|(&cell, height)| self.heights[cell as usize] = height);
        }

        self.wanted = wanted;
    }
}

/// Whether a strict point can be here, as far as the grid can tell.
fn fits(probe: &Probe, height: i32, sea: i32) -> bool {
    match probe.kind {
        // A peak is easily missed by the grid, but the ground cannot be higher than the peak.
        Kind::Mountains => height >= probe.height - probe.height_off - SLACK && height <= probe.height + probe.height_off,
        Kind::River => height <= sea + SLACK,
        Kind::Sea => height <= sea + 5 && (height - probe.height).abs() <= probe.height_off,
        Kind::Land | Kind::Canyon => (height - probe.height).abs() <= probe.height_off,
        Kind::Other => true,
    }
}
