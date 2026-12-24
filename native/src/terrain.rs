//! The ground of a world, as high as the search needs to know it.

use crate::noise::{LANES, lerp};
use crate::program::{Compiler, Id, Program, Spot, Step};
use crate::world::World;
use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};

const STEP: i32 = 16;

/// Seeds and places that teach what a depth usually means. Every depth is only calculated for a part of them.
const EXAMPLE_SEEDS: i64 = 64;
const EXAMPLES_PER_SEED: i32 = 512;
/// How many of those get their real height calculated: spread over all depths, and at both ends, because the highest
/// peaks are so rare that they would be missed.
const SPREAD: usize = 1024;
const ENDS: usize = 256;
const GROUP: usize = 16;
/// Estimates have to be this good for most places, or real heights are used.
const LARGEST_ERROR: i32 = 20;
/// Octaves that are smaller than this part of the largest one hardly change an estimate.
const DETAIL: f32 = 0.1;
/// How many blocks an estimate may change for most places when it leaves out noise that does not matter much. The next one
/// is tried when the ground is not right anymore with the first.
const TRIMMED_ERRORS: [i32; 4] = [5, 4, 3, 2];

/// How many blocks the sieve may be off for most places, and how much of what makes the ground different from place to
/// place it may lose. With more, it mostly guesses.
const SIEVE_LIMITS: (i32, f32) = (20, 0.45);
/// The same for small drawings. Those depend on short waves, and hardly on long ones.
const SMALL_SIEVE_LIMITS: (i32, f32) = (12, 0.2);
/// Drawings are small when the places where they look at the ground are closer together than this.
const SMALL_STEP: i32 = 128;

/// Places that tell which part of the formulas says the most about the ground.
const GUIDE_SEEDS: i64 = 32;
const GUIDE_PLACES: usize = 32;
/// How many blocks better a part has to be than the depth, or than one that is less work.
const GUIDE_BETTER: i32 = 3;

/// Places that tell whether a part of the formula matters for the surface.
const SURFACE_SEEDS: i64 = 12;
const SURFACE_PLACES: i32 = 40;
/// How many of those may be more than two blocks off without the underground, in percent. Those are mostly entrances of caves.
const SURFACE_WRONG: usize = 5;

/// The order that the game has them in.
const CLIMATE: [&str; 6] = ["temperature", "vegetation", "continents", "erosion", "depth", "ridges"];

/// Some steps, one of the octaves that they read, and how much the ground changes without it.
type Influence = (Vec<usize>, u32, f32);
type Influences = Vec<Influence>;

/// Everything about a generator that is the same for every seed.
pub struct Generator {
    pub program: Program,
    pub density: Id,
    /// The same without what only matters below the ground, such as most caves. Empty when that would not save much.
    pub surface: Program,
    /// Roughly how high the ground is, with only the part of the formulas that says the most about it, once per column.
    pub glimpse: Program,
    /// An even rougher one for sorting out seeds, with only the octaves that matter the most. Empty when there are no estimates.
    pub sieve: Program,
    /// The same for small drawings.
    pub small_sieve: Program,
    /// That part of `glimpse` and `sieve`. For most generators, it is what they call the depth.
    pub depth: Id,
    /// What biomes follow from: temperature, vegetation, continents, erosion, depth and ridges. Empty when it has a
    /// formula that is not supported.
    pub climate: Program,
    pub climate_roots: Vec<Id>,
    /// Which height a depth usually means, from the lowest to the highest depth.
    pub steps: Vec<(f32, f32)>,
    /// How many blocks estimates are off, for three quarters of all places.
    pub error: i32,
    pub min_y: i32,
    pub max_y: i32,
    pub sea_level: i32,
}

/// Finds a height between two of the steps.
fn height_after(steps: &[(f32, f32)], depth: f32) -> i32 {
    let after = steps.partition_point(|step| step.0 <= depth);

    if after == 0 || after == steps.len() {
        return steps[after.saturating_sub(1)].1 as i32;
    }

    let (from, to) = (steps[after - 1], steps[after]);
    lerp((depth - from.0) / (to.0 - from.0), from.1, to.1) as i32
}

impl Generator {
    pub fn new(json: &str) -> Result<Self, String> {
        let export: serde_json::Value = serde_json::from_str(json).map_err(|error| error.to_string())?;
        let whole = |name: &str| export[name].as_i64().map(|value| value as i32).ok_or_else(|| format!("there is no {name}"));
        let mut compiler = Compiler::new(&export)?;
        let density = compiler.compile(&export["roots"]["final_density"], Spot::Here)?;
        let program = compiler.finish();
        let mut compiler = Compiler::new(&export)?;
        let roots: Result<Vec<Id>, String> = CLIMATE.iter().map(|name| compiler.compile(&export["roots"][name], Spot::Here)).collect();
        let (climate, climate_roots) = roots.map_or_else(|_| (Program::default(), Vec::new()), |roots| (compiler.finish(), roots));
        let mut generator = Self {
            program,
            density,
            surface: Program::default(),
            climate,
            climate_roots,
            glimpse: Program::default(),
            sieve: Program::default(),
            small_sieve: Program::default(),
            depth: 0,
            steps: Vec::new(),
            error: i32::MAX,
            min_y: whole("min_y")?,
            max_y: whole("max_y")?,
            sea_level: whole("sea_level")?,
        };
        generator.leave_out_underground();

        let real = generator.guide_heights();

        // Some mods hide important things in the details, so those need all of them.
        for simplify in [Some(DETAIL), None] {
            let mut compiler = Compiler::new(&export)?;

            if let Some(smallest) = simplify {
                compiler = compiler.simplified(smallest);
            }

            // Formulas that are too special for an estimate can still be fine for real heights.
            let Ok(depth) = compiler.compile(&export["roots"]["depth"], Spot::Here) else { break };
            // Nothing is lost when these have something that is not supported.
            let _ = compiler.compile(&export["roots"]["final_density"], Spot::Here);
            generator.glimpse = compiler.finish();
            let guide = generator.best_guide(depth, &real);
            (generator.glimpse, generator.depth) = generator.glimpse.only(guide);
            generator.learn();

            if generator.error <= LARGEST_ERROR {
                generator.glimpse = generator.without_cells(generator.glimpse.clone());
                generator.trim();
                let ways = generator.ways();
                let limits = std::env::var("LIMITS").map_or(SIEVE_LIMITS, |text| { let mut parts = text.split(' '); (parts.next().unwrap().parse().unwrap(), parts.next().unwrap().parse().unwrap()) });
                generator.sieve = generator.make_sieve(&ways, limits);
                generator.small_sieve = generator.make_sieve(&ways, SMALL_SIEVE_LIMITS);
                return Ok(generator);
            }
        }

        generator.steps.clear();
        Ok(generator)
    }

    /// Caves are the most expensive part of many formulas, and nobody sees them from above. Formulas do not say what a cave
    /// is, so this tries what happens to the surface when one side of a choice is always taken.
    fn leave_out_underground(&mut self) {
        let whole = self.program.octaves_per_height(self.density);
        let places: Vec<(i64, i32, i32)> = (0..SURFACE_SEEDS).flat_map(|seed| (0..SURFACE_PLACES).map(move |i| (seed * 91 + 17, i * 1709 % 9001, i * 2203 % 8009))).collect();
        let mut world = World::new(&self.program);
        let real: Vec<i32> = places.iter().map(|&(seed, x, z)| {
            world.open(seed);
            self.height(&mut world, x, z)
        }).collect();
        drop(world);
        let mut program = self.program.clone();

        // From the end, because the last choices have the most below them.
        for id in (0..program.nodes.len()).rev() {
            if program.nodes[id].flat || !program.needed(self.density)[id] {
                continue;
            }

            let sides = match program.nodes[id].step {
                Step::Least(a, b) | Step::Most(a, b) => [a, b],
                Step::Range { inside, outside, .. } => [inside, outside],
                _ => continue,
            };
            let before = program.octaves_per_height(self.density);

            for side in sides {
                let mut less = program.clone();
                less.nodes[id].step = Step::Linear(side, 1.0, 0.0);

                if less.octaves_per_height(self.density) < before && self.has_surface(&less, &places, &real) {
                    program = less;
                    break;
                }
            }
        }

        if program.octaves_per_height(self.density) * 4 <= whole * 3 {
            self.surface = program.trimmed(self.density, &vec![u32::MAX; program.nodes.len()]);
        }
    }

    fn has_surface(&self, program: &Program, places: &[(i64, i32, i32)], real: &[i32]) -> bool {
        let mut world = World::new(program);
        let mut opened = i64::MIN;
        let mut wrong = 0;

        // Ends as soon as it is clear.
        places.iter().zip(real).all(|(&(seed, x, z), real)| {
            if seed != opened {
                world.open(seed);
                opened = seed;
            }

            wrong += usize::from((self.height(&mut world, x, z) - real).abs() > 2);
            wrong * 100 <= places.len() * SURFACE_WRONG
        })
    }

    fn guide_heights(&self) -> Vec<i32> {
        let mut world = World::new(&self.program);
        (0..GUIDE_SEEDS).flat_map(|seed| {
            world.open(seed * 77 + 5);
            let places: Vec<i32> = (0..GUIDE_PLACES).map(|i| {
                let (x, z) = Self::guide_place(i);
                self.height(&mut world, x, z)
            }).collect();
            places
        }).collect()
    }

    fn guide_place(i: usize) -> (i32, i32) {
        (i as i32 * 1409, (i * 11 % GUIDE_PLACES) as i32 * 1613)
    }

    /// The game has a formula for how deep a place is, but some mods mix other things into it, and have a much better one
    /// somewhere else. So this looks how well every single part of all formulas tells how high the ground is.
    fn best_guide(&self, depth: Id, real: &[i32]) -> Id {
        let program = &self.glimpse;
        let mut world = World::new(program);
        // The graphics card cannot read the oldest noise.
        let fast: Vec<Id> = (0..program.nodes.len()).filter(|&id| {
            let node = &program.nodes[id];
            !matches!(node.step, Step::Constant(_)) && !program.needed(id as Id).iter().zip(&program.nodes).any(|(needed, node)| *needed && matches!(node.step, Step::Blended { .. }))
        }).map(|id| id as Id).collect();
        let mut values = vec![Vec::with_capacity(real.len()); fast.len()];

        for seed in 0..GUIDE_SEEDS {
            world.open(seed * 77 + 5);

            for first in (0..GUIDE_PLACES).step_by(LANES) {
                world.go_to(&std::array::from_fn(|lane| Self::guide_place(first + lane).0), self.sea_level, &std::array::from_fn(|lane| Self::guide_place(first + lane).1));

                for (list, &id) in values.iter_mut().zip(&fast) {
                    list.extend(world.get(id));
                }
            }
        }

        let error = |list: &[f32]| {
            let mut samples: Vec<(f32, i32)> = list.iter().copied().zip(real.iter().copied()).collect();
            samples.sort_by(|a, b| a.0.total_cmp(&b.0));
            let steps = Self::steps_of(&samples);
            let mut errors: Vec<i32> = samples.iter().map(|sample| (height_after(&steps, sample.0) - sample.1).abs()).collect();
            errors.sort_unstable();
            errors[errors.len() * 3 / 4]
        };
        // Those that are the same for a whole column come first, because reading noise at other heights is a lot more work.
        let work = |id: Id| (!program.nodes[id as usize].flat, program.only(id).0.octaves, id);
        let mut found: Vec<(Id, i32)> = fast.iter().zip(&values).map(|(&id, list)| (id, error(list))).collect();
        let Some(usual) = found.iter().find(|guide| guide.0 == depth).map(|guide| guide.1) else { return depth };
        found.sort_by_key(|guide| guide.1);
        let best = found[0].1;

        if best + GUIDE_BETTER > usual {
            return depth;
        }

        found.iter().take_while(|guide| guide.1 < best + GUIDE_BETTER).map(|guide| guide.0).min_by_key(|&id| work(id)).unwrap_or(depth)
    }

    /// The usual height for groups of samples that are sorted by their first number.
    fn steps_of(samples: &[(f32, i32)]) -> Vec<(f32, f32)> {
        samples.chunks(GROUP).map(|group| {
            let mut heights: Vec<i32> = group.iter().map(|sample| sample.1).collect();
            heights.sort_unstable();
            (group.iter().map(|sample| sample.0).sum::<f32>() / group.len() as f32, heights[heights.len() / 2] as f32)
        }).collect()
    }

    /// Generators first decide roughly how high the ground is. What that number means is different for each of them, so
    /// this learns it from places where the real height is known as well.
    fn learn(&mut self) {
        let mut world = World::new(&self.glimpse);
        let mut depths = Vec::new();

        for seed in 0..EXAMPLE_SEEDS {
            world.open(seed);

            for i in (0..EXAMPLES_PER_SEED).step_by(LANES) {
                let x = std::array::from_fn(|lane| (i + lane as i32) * 709);
                let z = std::array::from_fn(|lane| ((i + lane as i32) * 263 % EXAMPLES_PER_SEED) * 811);
                let found = self.depths(&mut world, &x, &z);
                depths.extend((0..LANES).map(|lane| (found[lane], seed, x[lane], z[lane])));
            }
        }

        drop(world);
        depths.sort_by(|a, b| a.0.total_cmp(&b.0));
        let last = depths.len() - 1;
        let mut chosen: Vec<usize> = (0..SPREAD).map(|i| i * last / (SPREAD - 1)).collect();
        // Every next step away from the end is a bit larger, until they are as far apart as the others.
        chosen.extend((0..ENDS).flat_map(|i| [i * i / (ENDS / 8), last - i * i / (ENDS / 8)]));
        chosen.sort_unstable();
        chosen.dedup();
        // One seed at a time, because opening one is the most work.
        let mut real: Vec<(f32, i32)> = vec![(0.0, 0); chosen.len()];
        let mut order: Vec<usize> = (0..chosen.len()).collect();
        order.sort_by_key(|&i| depths[chosen[i]].1);
        let mut world = World::new(&self.program);
        let mut opened = -1;

        for i in order {
            let (depth, seed, x, z) = depths[chosen[i]];

            if seed != opened {
                world.open(seed);
                opened = seed;
            }

            real[i] = (depth, self.height(&mut world, x, z));
        }

        drop(world);
        self.steps = Self::steps_of(&real);
        let mut errors: Vec<i32> = (0..SPREAD).filter_map(|i| chosen.binary_search(&(i * last / (SPREAD - 1))).ok()).map(|i| (self.usual_height(real[i].0) - real[i].1).abs()).collect();
        errors.sort_unstable();
        self.error = errors[errors.len() * 3 / 4];
    }

    /// The two ways to leave out octaves: at single places, or everywhere at once. Those are often the same.
    fn ways(&self) -> Vec<Influences> {
        let single = self.influences();
        let whole = self.table_influences(&single);
        if single.len() == whole.len() { vec![single] } else { vec![single, whole] }
    }

    /// Leaves out as many octaves as possible while the ground is still high in about the same places. The seeds that get
    /// through this are looked at with all octaves after it.
    fn make_sieve(&self, ways: &[Influences], limits: (i32, f32)) -> Program {
        let real = self.heights_at(&self.glimpse, &self.places());
        let average = real.iter().sum::<i32>() as f32 / real.len() as f32;
        let spread = real.iter().map(|&height| (height as f32 - average).powi(2)).sum::<f32>();
        ways.iter().map(|influences| {
            let (mut low, mut high) = (0, influences.len());

            while low < high {
                let middle = (low + high).div_ceil(2);
                let (program, error) = self.without_of(&real, influences, middle);
                let lost = real.iter().zip(self.heights_at(&program, &self.places())).map(|(a, b)| ((a - b) as f32).powi(2)).sum::<f32>();
                if error <= limits.0 && lost <= spread * limits.1 { low = middle } else { high = middle - 1 }
            }

            self.without_of(&real, influences, low).0
        }).min_by_key(Program::work_per_seed).unwrap_or_else(|| self.glimpse.clone())
    }

    /// Leaves out as many octaves as possible while the ground stays about the same.
    fn trim(&mut self) {
        let ways = self.ways();
        let (whole, steps, error) = (self.glimpse.clone(), self.steps.clone(), self.error);

        // Estimates that are not exact anyway hardly get worse from a change of half as many blocks.
        for allowed in std::iter::once(error / 2).filter(|&more| more > TRIMMED_ERRORS[0]).chain(TRIMMED_ERRORS) {
            let real = self.heights_at(&self.glimpse, &self.places());
            let less = ways.iter().map(|influences| {
                let (mut low, mut high) = (0, influences.len());

                while low < high {
                    let middle = (low + high).div_ceil(2);
                    if self.without_of(&real, influences, middle).1 <= allowed { low = middle } else { high = middle - 1 }
                }

                self.without_of(&real, influences, low).0
            }).min_by_key(Program::work_per_seed);
            let Some(less) = less else { return };
            self.glimpse = less;
            self.learn();

            // A little worse is fine, because many more seeds in the same time are worth more.
            if self.error <= LARGEST_ERROR.max(error + TRIMMED_ERRORS[0] + 1) {
                return;
            }

            (self.glimpse, self.steps, self.error) = (whole.clone(), steps.clone(), error);
        }
    }

    /// How much every octave of every noise changes the ground, from the least to the most: the steps, the octave, and the
    /// average square of the difference in blocks. Mods combine dozens of noises, and most of them hardly do anything.
    /// Slopes come from the same noise a few blocks further, so all of these have to lose the same octaves.
    pub fn influences(&self) -> Influences {
        let needed = self.glimpse.needed(self.depth);

        let mut together: Vec<(usize, u64, u64, Spot, Vec<usize>)> = Vec::new();

        for (id, node) in self.glimpse.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
            let Step::Noise { noise, scale_xz, scale_y, spot, .. } = node.step else { continue };
            let same = (noise, scale_xz.to_bits(), scale_y.to_bits(), spot);

            match together.iter_mut().find(|group| (group.0, group.1, group.2, group.3) == same) {
                Some(group) => group.4.push(id),
                None => together.push((same.0, same.1, same.2, same.3, vec![id])),
            }
        }

        self.influences_of(together.into_iter().map(|group| (self.glimpse.noises[group.0].len() as u32 / 2, group.4)).chain(self.fast_groups()), &Vec::new())
    }

    /// The same for every octave of a noise at all places that read it. Only without all of those, it does not have to be
    /// shuffled for every seed.
    fn table_influences(&self, known: &Influences) -> Influences {
        let needed = self.glimpse.needed(self.depth);
        self.influences_of((0..self.glimpse.noises.len()).map(|noise| {
            (self.glimpse.noises[noise].len() as u32 / 2, (0..self.glimpse.nodes.len()).filter(|&id| needed[id] && matches!(self.glimpse.nodes[id].step, Step::Noise { noise: other, .. } if other == noise)).collect())
        }).chain(self.fast_groups()), known)
    }

    /// Noises without tables do not have to lose the same octaves, because they are never read again nearby.
    fn fast_groups(&self) -> impl Iterator<Item = (u32, Vec<usize>)> {
        let needed = self.glimpse.needed(self.depth);
        self.glimpse.nodes.iter().zip(needed).enumerate().filter_map(|(id, (node, needed))| match node.step {
            Step::Fast { noise, .. } if needed => Some((self.glimpse.fast[noise].octaves, vec![id])),
            _ => None,
        })
    }

    /// Those that are already known do not have to be found again, which saves half of the work for many mods.
    fn influences_of(&self, groups: impl Iterator<Item = (u32, Vec<usize>)>, known: &Influences) -> Influences {
        let places = self.places();
        let whole = self.heights_at(&self.glimpse, &places);
        let known: HashMap<(&[usize], u32), f32> = known.iter().map(|(ids, octave, change)| ((ids.as_slice(), *octave), *change)).collect();
        let jobs: Vec<(Vec<usize>, u32)> = groups.flat_map(|(octaves, ids)| (0..octaves).map(move |octave| (ids.clone(), octave))).collect();
        let next = AtomicUsize::new(0);
        let work = || {
            let mut masks = vec![u32::MAX; self.glimpse.nodes.len()];
            let mut found = Vec::new();

            while let Some((ids, octave)) = jobs.get(next.fetch_add(1, Ordering::Relaxed)) {
                if let Some(&change) = known.get(&(ids.as_slice(), *octave)) {
                    found.push((ids.clone(), *octave, change));
                    continue;
                }

                ids.iter().for_each(|&id| masks[id] = !(1 << octave));
                let without = self.heights_at(&self.glimpse.trimmed(self.depth, &masks), &places);
                let change = whole.iter().zip(&without).map(|(a, b)| (a - b).pow(2) as f32).sum::<f32>() / whole.len() as f32;
                found.push((ids.clone(), *octave, change));
                ids.iter().for_each(|&id| masks[id] = u32::MAX);
            }

            found
        };
        // The game is still running, so it keeps some of the processor.
        let threads = std::thread::available_parallelism().map_or(1, |threads| threads.get() * 3 / 4).max(1);
        let mut influences: Influences = std::thread::scope(|scope| {
            let workers: Vec<_> = (0..threads).map(|_| scope.spawn(&work)).collect();
            workers.into_iter().flat_map(|worker| worker.join().unwrap_or_default()).collect()
        });
        // Always in the same order, no matter which thread was faster.
        influences.sort_by(|a, b| (a.2 / self.work_of(&a.0)).total_cmp(&(b.2 / self.work_of(&b.0))).then_with(|| a.0.cmp(&b.0)).then(a.1.cmp(&b.1)));
        influences
    }

    /// How much work an octave of these steps is, compared to one of the usual noise.
    fn work_of(&self, ids: &[usize]) -> f32 {
        match ids.first().map(|&id| &self.glimpse.nodes[id].step) {
            Some(&Step::Fast { noise, .. }) => self.glimpse.fast[noise].work(),
            _ => 1.0,
        }
    }

    /// The program without so many of the octaves that matter the least, and how far that is off for most places.
    pub fn without(&self, influences: &[Influence], count: usize) -> (Program, i32) {
        self.without_of(&self.heights_at(&self.glimpse, &self.places()), influences, count)
    }

    /// The same when the heights with all octaves are already known.
    fn without_of(&self, whole: &[i32], influences: &[Influence], count: usize) -> (Program, i32) {
        let mut masks = vec![u32::MAX; self.glimpse.nodes.len()];

        for (ids, octave, _) in &influences[..count] {
            ids.iter().for_each(|&id| masks[id] &= !(1 << octave));
        }

        let program = self.glimpse.trimmed(self.depth, &masks);
        let less = self.heights_at(&program, &self.places());
        let mut errors: Vec<i32> = whole.iter().zip(&less).map(|(a, b)| (a - b).abs()).collect();
        errors.sort_unstable();
        (program, errors[errors.len() * 3 / 4])
    }

    /// Cells with random points often make rare things such as small islands, which do not help to sort out seeds. They are
    /// a lot of work, so this leaves them out when that hardly changes anything at most places.
    fn without_cells(&self, program: Program) -> Program {
        if program.cells.is_empty() {
            return program;
        }

        let places = self.places();
        let mut less = program.clone();
        let mut world = World::new(&program);
        let ids: Vec<usize> = (0..program.nodes.len()).filter(|&id| matches!(program.nodes[id].step, Step::Cells { .. })).collect();
        let mut values = vec![Vec::new(); ids.len()];

        for (seed, x, z) in &places {
            world.open(*seed);
            world.go_to(x, self.sea_level, z);
            values.iter_mut().zip(&ids).for_each(|(list, &id)| list.extend(world.get(id as Id)));
        }

        for (mut list, id) in values.into_iter().zip(ids) {
            list.sort_unstable_by(f32::total_cmp);
            less.nodes[id].step = Step::Constant(list[list.len() / 2]);
        }

        let mut errors: Vec<i32> = self.heights_at(&program, &places).iter().zip(self.heights_at(&less, &places)).map(|(a, b)| (a - b).abs()).collect();
        errors.sort_unstable();
        less.cells.clear();
        if errors[errors.len() * 3 / 4] <= TRIMMED_ERRORS[0] { less } else { program }
    }

    fn places(&self) -> Vec<(i64, [i32; LANES], [i32; LANES])> {
        (0..128).map(|i| (1000 + i / 4, std::array::from_fn(|lane| (i as i32 * 8 + lane as i32) * 709 % 9001), std::array::from_fn(|lane| (i as i32 * 8 + lane as i32) * 1013 % 8009))).collect()
    }

    fn heights_at(&self, program: &Program, places: &[(i64, [i32; LANES], [i32; LANES])]) -> Vec<i32> {
        let mut world = World::new(program);
        let mut opened = i64::MIN;
        places.iter().flat_map(|(seed, x, z)| {
            if *seed != opened {
                world.open(*seed);
                opened = *seed;
            }

            self.depths(&mut world, x, z).map(|depth| self.usual_height(depth))
        }).collect()
    }

    fn usual_height(&self, depth: f32) -> i32 {
        height_after(&self.steps, depth)
    }

    /// The formulas for sorting out seeds, for a drawing that looks at the ground every so many blocks.
    pub fn sieve_for(&self, step: i32) -> &Program {
        if step < SMALL_STEP { &self.small_sieve } else { &self.sieve }
    }

    /// Whether the ground can be estimated. Otherwise the real height is always used.
    pub fn can_estimate(&self) -> bool {
        !self.steps.is_empty()
    }

    /// The world has to belong to the `glimpse` program.
    pub fn depths(&self, world: &mut World, x: &[i32; LANES], z: &[i32; LANES]) -> [f32; LANES] {
        world.go_to(x, self.sea_level, z);
        world.get(self.depth)
    }

    /// The world has to belong to the `glimpse` program, too.
    pub fn estimates(&self, world: &mut World, x: &[i32; LANES], z: &[i32; LANES]) -> [i32; LANES] {
        self.depths(world, x, z).map(|depth| self.usual_height(depth))
    }

    /// The highest solid block of a column.
    pub fn height(&self, world: &mut World, x: i32, z: i32) -> i32 {
        world.go_to(&[x; LANES], self.sea_level, &[z; LANES]);
        self.height_here(world)
    }

    /// Says which eight columns will probably be needed soon. That costs nothing, but makes them faster.
    pub fn prepare(&self, world: &mut World, group: usize, x: &[i32; LANES], z: &[i32; LANES]) {
        world.prepare_columns(group, x, self.sea_level, z);
    }

    /// The same as [`Self::height`], for one of the columns that were prepared for this seed.
    pub fn prepared_height(&self, world: &mut World, group: usize, lane: usize) -> i32 {
        world.choose(group, lane);
        self.height_here(world)
    }

    fn height_here(&self, world: &mut World) -> i32 {
        let mut solid = |heights: &[i32; LANES]| {
            world.climb_to(heights);
            let above = world.is_positive(self.density);
            std::array::from_fn::<bool, LANES, _>(|lane| above >> lane & 1 != 0)
        };
        let mut top = self.max_y - STEP;

        let found = loop {
            if top <= self.min_y {
                return self.min_y;
            }

            let heights = std::array::from_fn(|lane| (top - lane as i32 * STEP).max(self.min_y));

            if let Some(lane) = solid(&heights).iter().zip(heights).position(|(&solid, height)| solid && height > self.min_y) {
                break heights[lane];
            }

            top -= STEP * LANES as i32;
        };

        // Large steps can go straight through a thin roof of a cave, and that roof is the ground to stand on. The lanes
        // that are left already look closer at the ground that was found.
        const NEAR: [i32; LANES] = [4, 8, 12, 24, 40, 56, 72, 88];
        // Above flooded caves at the coast, the ground can be a roof of only five blocks.
        const BETWEEN: [i32; LANES] = [16, 20, 28, 32, 36, 44, 48, 52];
        let near = NEAR.map(|above| found + above);
        let is_solid = solid(&near);
        let is_ground = |lane: usize| is_solid[lane] && near[lane] < self.max_y;
        let high = (3..LANES).rev().find(|&lane| is_ground(lane)).map(|lane| near[lane]);
        let thin = if found < self.sea_level {
            let between = BETWEEN.map(|above| found + above);
            let is_solid = solid(&between);
            (0..LANES).rev().find(|&lane| is_solid[lane] && between[lane] < self.max_y).map(|lane| between[lane])
        } else {
            None
        };
        let ground = if let Some(height) = high.max(thin) {
            height
        } else if is_ground(1) {
            found + if is_ground(2) { 12 } else { 8 }
        } else {
            found + if is_ground(0) { 4 } else { 0 }
        };
        let last: [i32; LANES] = std::array::from_fn(|lane| ground + lane as i32);
        last[solid(&last)[1..].iter().position(|solid| !solid).unwrap_or(LANES - 1)]
    }
}
