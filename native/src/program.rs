//! Turns the formulas of a generator into a list of steps without any repetition.

use crate::cells::{CellShape, Metric, Wanted};
use crate::fast::{FastKind, FastMetric, FastShape, Fractal};
use crate::noise::{BlendedShape, LANES, Lanes, NoiseShape, Normalize};
use serde_json::{Map, Value};
use std::collections::HashMap;

pub type Id = u32;

/// Where a formula is asked: at the place itself, or at the corner of its 4 by 4 column at height 0, as the game does
/// for everything that is the same for a whole column.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Spot {
    Here,
    Column,
}

#[derive(Clone, Debug)]
pub enum Step {
    Constant(f32),
    Add(Id, Id),
    Multiply(Id, Id),
    Least(Id, Id),
    Most(Id, Id),
    /// Adds a number after multiplying with another one.
    Linear(Id, f32, f32),
    Absolute(Id),
    Square(Id),
    Cube(Id),
    /// Makes numbers below zero smaller.
    ShrinkNegative(Id, f32),
    Squeeze(Id),
    Clamp(Id, f32, f32),
    Root(Id),
    Inverse(Id),
    /// Goes from the second formula to the third one while the first goes from 0 to 1.
    Mix(Id, Id, Id),
    Sine(Id),
    Cosine(Id),
    Floor(Id),
    Ceiling(Id),
    Coordinate { axis: u8, spot: Spot },
    Gradient { from_y: f64, to_y: f64, from: f64, to: f64 },
    /// Only the octaves of the mask count, one bit for each.
    Noise { noise: usize, scale_xz: f64, scale_y: f64, shift: [Option<Id>; 3], spot: Spot, mask: u32 },
    /// The noise that places are shifted by. It is always read flat, and once with its directions switched.
    Shift { noise: usize, order: [Option<u8>; 3], spot: Spot },
    /// Noise that is wider in some places, for caves.
    Rarity { noise: usize, input: Id, wide: bool, spot: Spot },
    Blended { shape: usize, spot: Spot },
    Range { input: Id, low: f32, high: f32, inside: Id, outside: Id },
    Spline { spline: usize },
    /// The random points of a grid. Those that miss the condition lead to the last number.
    Cells { cells: usize, wanted: Wanted, otherwise: f32 },
    /// Noise of another library, which needs no tables. It also has a mask for its octaves.
    Fast { noise: usize, scale_xz: f64, scale_y: f64, shift: [Option<Id>; 3], spot: Spot, mask: u32 },
    /// The first formula at a place that is so many whole blocks further.
    Moved { input: Id, by: [Id; 3], spot: Spot },
}

impl Step {
    /// Goes through the formulas that this one needs itself. Those of splines and cells are kept with them.
    fn change_ids(&mut self, change: &mut impl FnMut(&mut Id)) {
        match self {
            Self::Add(a, b) | Self::Multiply(a, b) | Self::Least(a, b) | Self::Most(a, b) => [a, b].into_iter().for_each(change),
            Self::Linear(a, ..) | Self::Absolute(a) | Self::Square(a) | Self::Cube(a) | Self::ShrinkNegative(a, _) | Self::Squeeze(a) | Self::Clamp(a, ..)
            | Self::Root(a) | Self::Inverse(a) | Self::Sine(a) | Self::Cosine(a) | Self::Floor(a) | Self::Ceiling(a) => change(a),
            Self::Mix(a, b, c) => [a, b, c].into_iter().for_each(change),
            Self::Noise { shift, .. } | Self::Fast { shift, .. } => shift.iter_mut().flatten().for_each(change),
            Self::Rarity { input, .. } => change(input),
            Self::Range { input, inside, outside, .. } => [input, inside, outside].into_iter().for_each(change),
            Self::Moved { input, by, .. } => {
                change(input);
                by.iter_mut().for_each(change);
            }
            Self::Constant(_) | Self::Coordinate { .. } | Self::Gradient { .. } | Self::Shift { .. } | Self::Blended { .. } | Self::Spline { .. } | Self::Cells { .. } => {}
        }
    }
}

#[derive(Clone, Debug)]
pub struct Spline {
    pub coordinate: Id,
    pub locations: Vec<f32>,
    pub values: Vec<SplineValue>,
    pub slopes: Vec<f32>,
    /// The same once more for every part between two points, see [`Self::part`].
    parts: Vec<f32>,
    pub has_splines: bool,
    /// Some mods have points that are not in order, and the game then finds whatever its search ends at.
    pub in_order: bool,
    /// Whether it is the same for a whole column, with everything in it.
    pub flat: bool,
}

/// What is known about the part of a spline that a place is in, for eight places.
pub struct Part {
    pub start: Lanes,
    pub width: Lanes,
    pub slope_from: Lanes,
    pub slope_to: Lanes,
    /// Zero when there is another spline.
    pub from: Lanes,
    pub to: Lanes,
}

impl Spline {
    const NUMBERS: usize = 6;

    /// Every kind of number for all parts, then the next kind. The first and the last part have only one end.
    fn find_parts(&mut self) {
        let last = self.locations.len() - 1;
        let ends: Vec<_> = (0..=self.locations.len()).map(|part| (part.saturating_sub(1), part.min(last))).collect();
        let value = |point: usize| if let SplineValue::Constant(value) = self.values[point] { value } else { 0.0 };
        let numbers: [&dyn Fn((usize, usize)) -> f32; Self::NUMBERS] = [&|(from, _)| self.locations[from], &|(from, to)| self.locations[to] - self.locations[from],
            &|(from, _)| self.slopes[from], &|(_, to)| self.slopes[to], &|(from, _)| value(from), &|(_, to)| value(to)];
        self.parts = numbers.iter().flat_map(|number| ends.iter().map(|&ends| number(ends))).collect();
    }

    /// How many points are at or before each place.
    #[inline(always)]
    pub fn count(&self, at: &Lanes) -> [i32; LANES] {
        if !self.in_order {
            return at.map(|at| self.locations.partition_point(|&location| location <= at) as i32);
        }

        let mut count = [0; LANES];

        // Counting is faster than searching, because it works the same way for all places.
        for &location in &self.locations {
            for lane in 0..LANES {
                count[lane] += i32::from(location <= at[lane]);
            }
        }

        count
    }

    /// The numbers of the parts after so many points.
    #[inline(always)]
    pub fn part(&self, count: &[i32; LANES]) -> Part {
        let length = self.locations.len() + 1;
        assert!(self.parts.len() == length * Self::NUMBERS);
        let index = count.map(|count| (count as usize).min(length - 1));

        #[cfg(target_arch = "x86_64")]
        if cfg!(target_feature = "avx2") {
            use std::arch::x86_64::*;

            let index = index.map(|index| index as i32);
            let row = |number: usize| {
                let mut result = [0.0; LANES];
                // The index is within the row, and there are six of those.
                unsafe {
                    let all = _mm256_i32gather_ps::<4>(self.parts.as_ptr().add(number * length), _mm256_loadu_si256(index.as_ptr().cast()));
                    _mm256_storeu_ps(result.as_mut_ptr(), all);
                }
                result
            };
            return Part { start: row(0), width: row(1), slope_from: row(2), slope_to: row(3), from: row(4), to: row(5) };
        }

        let row = |number: usize| index.map(|index| self.parts[number * length + index]);
        Part { start: row(0), width: row(1), slope_from: row(2), slope_to: row(3), from: row(4), to: row(5) }
    }
}

#[derive(Clone, Copy, Debug)]
pub enum SplineValue {
    Constant(f32),
    Spline(usize),
}

/// A step, and whether it is the same for a whole column.
#[derive(Clone, Debug)]
pub struct Node {
    pub step: Step,
    pub flat: bool,
    /// Between which numbers the result always is.
    pub low: f32,
    pub high: f32,
    /// About how much work it is, together with everything that it needs.
    pub work: u32,
}

#[derive(Clone, Default, Debug)]
pub struct Program {
    pub nodes: Vec<Node>,
    pub splines: Vec<Spline>,
    pub noises: Vec<NoiseShape>,
    pub blended: Vec<BlendedShape>,
    pub cells: Vec<CellShape>,
    pub fast: Vec<FastShape>,
    /// Where the octaves of every noise start in memory, the blended ones last.
    pub spaces: Vec<usize>,
    pub octaves: usize,
}

impl Program {
    /// The octaves that are read for one place, two for every bit of a mask because of the two halves.
    pub fn octaves_per_place(&self) -> usize {
        self.nodes.iter().map(|node| match node.step {
            Step::Noise { noise, mask, .. } => (mask & self.noises[noise].mask()).count_ones() as usize * 2,
            Step::Shift { noise, .. } | Step::Rarity { noise, .. } => self.noises[noise].len(),
            Step::Fast { noise, mask, .. } => self.fast[noise].left(mask) as usize * self.fast[noise].work() as usize,
            _ => 0,
        }).sum()
    }

    /// About how much work it is to sort out a seed, measured on a graphics card: shuffling an octave takes about as
    /// long as reading one at all places.
    pub fn work_per_seed(&self) -> usize {
        self.octaves + self.octaves_per_place()
    }

    /// How many octaves a formula reads again for every height. The others are the same for a whole column.
    pub fn octaves_per_height(&self, root: Id) -> usize {
        self.nodes.iter().zip(self.needed(root)).filter(|(node, needed)| *needed && !node.flat).map(|(node, _)| match node.step {
            Step::Noise { noise, .. } | Step::Shift { noise, .. } | Step::Rarity { noise, .. } => self.noises[noise].len(),
            Step::Blended { .. } => BlendedShape::LEN,
            _ => 0,
        }).sum()
    }

    /// Everything that a formula needs.
    pub fn needed(&self, root: Id) -> Vec<bool> {
        let mut needed = vec![false; self.nodes.len()];
        needed[root as usize] = true;

        // Steps only use the ones before them.
        for id in (0..self.nodes.len()).rev() {
            if needed[id] {
                self.uses(&self.nodes[id].step, &mut |other| needed[other as usize] = true);
            }
        }

        needed
    }

    pub fn uses(&self, step: &Step, found: &mut impl FnMut(Id)) {
        match *step {
            Step::Add(a, b) | Step::Multiply(a, b) | Step::Least(a, b) | Step::Most(a, b) => [a, b].into_iter().for_each(found),
            Step::Linear(a, ..) | Step::Absolute(a) | Step::Square(a) | Step::Cube(a) | Step::ShrinkNegative(a, _) | Step::Squeeze(a) | Step::Clamp(a, ..)
            | Step::Root(a) | Step::Inverse(a) | Step::Sine(a) | Step::Cosine(a) | Step::Floor(a) | Step::Ceiling(a) => found(a),
            Step::Mix(a, b, c) => [a, b, c].into_iter().for_each(found),
            Step::Noise { shift, mask, .. } if mask != 0 => shift.into_iter().flatten().for_each(found),
            Step::Fast { shift, .. } => shift.into_iter().flatten().for_each(found),
            Step::Rarity { input, .. } => found(input),
            Step::Range { input, inside, outside, .. } => [input, inside, outside].into_iter().for_each(found),
            Step::Spline { spline } => self.spline_uses(spline, found),
            Step::Cells { cells, .. } => self.cells[cells].condition.iter().for_each(|condition| found(condition.0)),
            Step::Moved { input, by, .. } => [input, by[0], by[1], by[2]].into_iter().for_each(found),
            Step::Constant(_) | Step::Coordinate { .. } | Step::Gradient { .. } | Step::Noise { .. } | Step::Shift { .. } | Step::Blended { .. } => {}
        }
    }

    fn spline_uses(&self, index: usize, found: &mut dyn FnMut(Id)) {
        let spline = &self.splines[index];
        found(spline.coordinate);

        for value in &spline.values {
            if let SplineValue::Spline(inner) = *value {
                self.spline_uses(inner, found);
            }
        }
    }

    /// The same without what is only needed at other places.
    pub fn needed_here(&self, root: Id) -> Vec<bool> {
        let mut needed = vec![false; self.nodes.len()];
        needed[root as usize] = true;

        for id in (0..self.nodes.len()).rev() {
            if needed[id] {
                match self.nodes[id].step {
                    Step::Cells { .. } => {}
                    Step::Moved { by, .. } => by.into_iter().for_each(|other| needed[other as usize] = true),
                    ref step => self.uses(step, &mut |other| needed[other as usize] = true),
                }
            }
        }

        needed
    }

    /// The same formulas without some octaves. Those that nothing reads anymore do not have to be shuffled either.
    pub fn trimmed(&self, root: Id, masks: &[u32]) -> Self {
        let mut program = self.clone();

        for (node, &mask) in program.nodes.iter_mut().zip(masks) {
            if let Step::Noise { mask: own, .. } | Step::Fast { mask: own, .. } = &mut node.step {
                *own &= mask;
            }
        }

        let needed = program.needed(root);
        let mut read = vec![0u32; program.noises.len()];

        for (node, needed) in program.nodes.iter_mut().zip(needed) {
            if !needed {
                node.step = Step::Constant(0.0);
            }

            match node.step {
                Step::Noise { noise, mask, .. } => read[noise] |= mask,
                Step::Shift { noise, .. } | Step::Rarity { noise, .. } => read[noise] = u32::MAX,
                _ => {}
            }
        }

        for node in &mut program.nodes {
            if let Step::Noise { noise, mask, .. } = &mut node.step {
                // The bits move together with the octaves that are left.
                let kept = (0..32).filter(|bit| read[*noise] >> bit & 1 == 1);
                *mask = kept.enumerate().filter(|(_, bit)| *mask >> bit & 1 == 1).fold(0, |all, (place, _)| all | 1 << place);
            }
        }

        for (noise, read) in program.noises.iter_mut().zip(read) {
            noise.keep(read);
        }

        program.find_spaces();
        program
    }

    /// This spline, and all within it.
    pub fn mark_splines(&self, index: usize, found: &mut [bool]) {
        if !std::mem::replace(&mut found[index], true) {
            for value in &self.splines[index].values {
                if let SplineValue::Spline(inner) = *value {
                    self.mark_splines(inner, found);
                }
            }
        }
    }

    /// Only what one formula needs, and its new number.
    pub fn only(&self, root: Id) -> (Self, Id) {
        let needed = self.needed(root);
        let mut numbers = vec![0; self.nodes.len()];
        // Those are only a few numbers each.
        let mut program = Self { fast: self.fast.clone(), ..Self::default() };
        let mut splines = HashMap::new();
        let mut noises = HashMap::new();
        let mut blended = HashMap::new();
        let mut cell_ids = HashMap::new();

        for (id, node) in self.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
            let mut node = node.clone();
            node.step.change_ids(&mut |id| *id = numbers[*id as usize]);

            match &mut node.step {
                Step::Spline { spline } => *spline = self.copy_spline(*spline, &numbers, &mut program, &mut splines),
                Step::Noise { noise, .. } | Step::Shift { noise, .. } | Step::Rarity { noise, .. } => {
                    *noise = *noises.entry(*noise).or_insert_with(|| {
                        program.noises.push(self.noises[*noise].clone());
                        program.noises.len() - 1
                    });
                }
                Step::Cells { cells, .. } => {
                    *cells = *cell_ids.entry(*cells).or_insert_with(|| {
                        let mut shape = self.cells[*cells].clone();
                        shape.condition = shape.condition.map(|(id, low, high)| (numbers[id as usize], low, high));
                        program.cells.push(shape);
                        program.cells.len() - 1
                    });
                }
                Step::Blended { shape, .. } => {
                    *shape = *blended.entry(*shape).or_insert_with(|| {
                        program.blended.push(self.blended[*shape].clone());
                        program.blended.len() - 1
                    });
                }
                _ => {}
            }

            numbers[id] = program.nodes.len() as Id;
            program.nodes.push(node);
        }

        program.find_spaces();
        (program, numbers[root as usize])
    }

    fn copy_spline(&self, index: usize, numbers: &[Id], program: &mut Self, done: &mut HashMap<usize, usize>) -> usize {
        if let Some(&known) = done.get(&index) {
            return known;
        }

        let mut spline = self.splines[index].clone();
        spline.coordinate = numbers[spline.coordinate as usize];

        for value in &mut spline.values {
            if let SplineValue::Spline(inner) = value {
                *inner = self.copy_spline(*inner, numbers, program, done);
            }
        }

        program.splines.push(spline);
        done.insert(index, program.splines.len() - 1);
        program.splines.len() - 1
    }

    /// Decides where the octaves of every noise are in memory.
    fn find_spaces(&mut self) {
        let mut start = 0;
        self.spaces = self.noises.iter().map(NoiseShape::len).chain(self.blended.iter().map(|_| BlendedShape::LEN)).map(|length| {
            start += length;
            start - length
        }).collect();
        self.octaves = start;
    }

    pub fn blended_space(&self, index: usize) -> usize {
        self.spaces[self.noises.len() + index]
    }
}

pub struct Compiler<'a> {
    functions: &'a Map<String, Value>,
    noises: &'a Map<String, Value>,
    fast: Option<&'a Map<String, Value>>,
    program: Program,
    /// Formulas with a name, and formulas that look exactly the same.
    known: HashMap<(String, Spot), Id>,
    same: HashMap<String, Id>,
    noise_ids: HashMap<String, usize>,
    spline_ids: HashMap<(String, Spot), usize>,
    /// Leaves out details: noise that only shifts places a little, and octaves smaller than this part of the largest.
    simplify: Option<f32>,
}

type Result<T> = std::result::Result<T, String>;

fn number(object: &Map<String, Value>, name: &str) -> Result<f64> {
    object.get(name).and_then(Value::as_f64).ok_or_else(|| format!("there is no number {name}"))
}

fn list<'a>(object: &'a Map<String, Value>, name: &str) -> Result<&'a Vec<Value>> {
    object.get(name).and_then(Value::as_array).ok_or_else(|| format!("there is no list {name}"))
}

fn is_text(object: &Map<String, Value>, name: &str, text: &str) -> bool {
    object.get(name).and_then(Value::as_str) == Some(text)
}

const INPUT: &[&str] = &["argument", "input"];

fn or_number(object: &Map<String, Value>, name: &str, usual: f64) -> f64 {
    object.get(name).and_then(Value::as_f64).unwrap_or(usual)
}

impl<'a> Compiler<'a> {
    pub fn new(export: &'a Value) -> Result<Self> {
        let part = |name: &str| export.get(name).and_then(Value::as_object).ok_or_else(|| format!("there are no {name}"));
        Ok(Self {
            functions: part("functions")?,
            noises: part("noises")?,
            fast: part("fast_noises").ok(),
            program: Program::default(),
            known: HashMap::new(),
            same: HashMap::new(),
            noise_ids: HashMap::new(),
            spline_ids: HashMap::new(),
            simplify: None,
        })
    }

    pub fn simplified(mut self, smallest: f32) -> Self {
        self.simplify = Some(smallest);
        self
    }

    pub fn finish(mut self) -> Program {
        self.program.find_spaces();
        self.program
    }

    fn step(&self, id: Id) -> &Step {
        &self.program.nodes[id as usize].step
    }

    fn constant_of(&self, id: Id) -> Option<f32> {
        if let Step::Constant(value) = self.step(id) { Some(*value) } else { None }
    }

    fn push(&mut self, step: Step) -> Id {
        // Numbers that are already known do not have to be calculated again for every place.
        let step = match step {
            Step::Add(a, b) => match (self.constant_of(a), self.constant_of(b)) {
                (Some(a), Some(b)) => Step::Constant(a + b),
                (Some(a), _) => Step::Linear(b, 1.0, a),
                (_, Some(b)) => Step::Linear(a, 1.0, b),
                _ => step,
            },
            Step::Multiply(a, b) => match (self.constant_of(a), self.constant_of(b)) {
                (Some(a), Some(b)) => Step::Constant(a * b),
                (Some(0.0), _) | (_, Some(0.0)) => Step::Constant(0.0),
                (Some(a), _) => Step::Linear(b, a, 0.0),
                (_, Some(b)) => Step::Linear(a, b, 0.0),
                _ => step,
            },
            other => other,
        };
        let step = match step {
            Step::Linear(input, 1.0, 0.0) => return input,
            Step::Inverse(input) => self.constant_of(input).map_or(step, |value| Step::Constant(1.0 / value)),
            Step::Clamp(input, low, high) => self.constant_of(input).map_or(step, |value| Step::Constant(value.max(low).min(high))),
            Step::Linear(input, factor, extra) => match *self.step(input) {
                Step::Linear(inner, inner_factor, inner_extra) => Step::Linear(inner, inner_factor * factor, inner_extra * factor + extra),
                Step::Constant(value) => Step::Constant(value * factor + extra),
                _ => step,
            },
            other => other,
        };
        let text = format!("{step:?}");

        if let Some(&id) = self.same.get(&text) {
            return id;
        }

        let flat = self.is_flat(&step);
        let (low, high) = self.range_of(&step);
        let work = self.work_of(&step);
        let id = self.program.nodes.len() as Id;
        self.program.nodes.push(Node { step, flat, low, high, work });
        self.same.insert(text, id);
        id
    }

    /// Not exact for everything, but never too narrow.
    fn range_of(&self, step: &Step) -> (f32, f32) {
        let of = |id: Id| (self.program.nodes[id as usize].low, self.program.nodes[id as usize].high);
        let both = |a: (f32, f32), b: (f32, f32)| (a.0.min(b.0), a.1.max(b.1));
        const ANY: (f32, f32) = (f32::NEG_INFINITY, f32::INFINITY);
        match *step {
            Step::Constant(value) => (value, value),
            Step::Add(a, b) => (of(a).0 + of(b).0, of(a).1 + of(b).1),
            Step::Multiply(a, b) => {
                let (a, b) = (of(a), of(b));
                let all = [a.0 * b.0, a.0 * b.1, a.1 * b.0, a.1 * b.1];

                if all.iter().any(|value| value.is_nan()) { ANY } else { all.iter().fold((f32::INFINITY, f32::NEG_INFINITY), |range, &value| both(range, (value, value))) }
            }
            Step::Least(a, b) => (of(a).0.min(of(b).0), of(a).1.min(of(b).1)),
            Step::Most(a, b) => (of(a).0.max(of(b).0), of(a).1.max(of(b).1)),
            Step::Linear(a, factor, extra) => {
                let ends = (of(a).0 * factor + extra, of(a).1 * factor + extra);
                (ends.0.min(ends.1), ends.0.max(ends.1))
            }
            Step::Absolute(a) => (0.0, of(a).0.abs().max(of(a).1.abs())),
            Step::ShrinkNegative(a, _) => (of(a).0.min(0.0), of(a).1),
            Step::Squeeze(_) => (-0.5, 0.5),
            Step::Clamp(_, low, high) => (low, high),
            Step::Sine(_) | Step::Cosine(_) => (-1.0, 1.0),
            Step::Mix(_, a, b) => both(of(a), of(b)),
            Step::Gradient { from, to, .. } => (from.min(to) as f32, from.max(to) as f32),
            Step::Noise { noise, .. } => {
                let most = self.program.noises[noise].largest();
                (-most, most)
            }
            Step::Shift { noise, .. } => {
                let most = self.program.noises[noise].largest() * 4.0;
                (-most, most)
            }
            // Sixteen octaves that double, divided by about their sum.
            Step::Blended { .. } => (-1.1, 1.1),
            Step::Range { inside, outside, .. } => both(of(inside), of(outside)),
            Step::Cells { wanted: Wanted::Value, .. } => (0.0, 1.0),
            // Distances in cells can be larger than one.
            Step::Fast { noise, .. } if !matches!(self.program.fast[noise].kind, FastKind::Cells { .. }) => (-1.1, 1.1),
            Step::Moved { input, .. } => of(input),
            _ => ANY,
        }
    }

    fn work_of(&self, step: &Step) -> u32 {
        let of = |id: &Id| self.program.nodes[*id as usize].work;
        let own = match step {
            Step::Noise { noise, .. } | Step::Shift { noise, .. } | Step::Rarity { noise, .. } => self.program.noises[*noise].len() as u32 * 20,
            Step::Blended { .. } => BlendedShape::LEN as u32 * 20,
            Step::Spline { .. } | Step::Cells { .. } => 200,
            Step::Fast { noise, .. } => self.program.fast[*noise].octaves * 100,
            _ => 1,
        };
        let parts = match step {
            Step::Add(a, b) | Step::Multiply(a, b) | Step::Least(a, b) | Step::Most(a, b) => of(a).saturating_add(of(b)),
            Step::Linear(a, ..) | Step::Absolute(a) | Step::Square(a) | Step::Cube(a) | Step::ShrinkNegative(a, _) | Step::Squeeze(a) | Step::Inverse(a)
            | Step::Clamp(a, ..) | Step::Root(a) | Step::Sine(a) | Step::Cosine(a) | Step::Floor(a) | Step::Ceiling(a) | Step::Rarity { input: a, .. } => of(a),
            Step::Mix(a, b, c) | Step::Range { input: a, inside: b, outside: c, .. } => of(a).saturating_add(of(b)).saturating_add(of(c)),
            Step::Noise { shift, .. } | Step::Fast { shift, .. } => shift.iter().flatten().map(of).fold(0, u32::saturating_add),
            Step::Spline { spline } => of(&self.program.splines[*spline].coordinate),
            Step::Cells { cells, .. } => self.program.cells[*cells].condition.map_or(0, |condition| of(&condition.0)),
            Step::Moved { input, by, .. } => by.iter().map(of).fold(of(input), u32::saturating_add),
            _ => 0,
        };
        // What is the same for a whole column is usually known already.
        if self.is_flat(step) { 1 } else { own.saturating_add(parts) }
    }

    fn is_flat(&self, step: &Step) -> bool {
        let flat = |id: &Id| self.program.nodes[*id as usize].flat;
        match step {
            Step::Constant(_) => true,
            Step::Add(a, b) | Step::Multiply(a, b) | Step::Least(a, b) | Step::Most(a, b) => flat(a) && flat(b),
            Step::Linear(a, ..) | Step::Absolute(a) | Step::Square(a) | Step::Cube(a) | Step::ShrinkNegative(a, _) | Step::Squeeze(a)
            | Step::Clamp(a, ..) | Step::Root(a) | Step::Inverse(a) | Step::Sine(a) | Step::Cosine(a) | Step::Floor(a) | Step::Ceiling(a) => flat(a),
            Step::Mix(a, b, c) => flat(a) && flat(b) && flat(c),
            Step::Coordinate { axis, spot } => *axis != 1 || *spot == Spot::Column,
            Step::Gradient { .. } => false,
            Step::Noise { scale_y, shift, spot, .. } => (*spot == Spot::Column || *scale_y == 0.0) && shift.iter().flatten().all(flat),
            Step::Fast { scale_y, shift, spot, .. } => (*spot == Spot::Column || *scale_y == 0.0) && shift.iter().flatten().all(flat),
            Step::Shift { order, spot, .. } => *spot == Spot::Column || !order.contains(&Some(1)),
            Step::Rarity { input, spot, .. } => *spot == Spot::Column && flat(input),
            Step::Blended { spot, .. } => *spot == Spot::Column,
            Step::Range { input, inside, outside, .. } => flat(input) && flat(inside) && flat(outside),
            Step::Spline { spline } => self.spline_is_flat(*spline),
            Step::Cells { cells, .. } => self.program.cells[*cells].height == 0 || self.program.cells[*cells].spot == Spot::Column,
            Step::Moved { input, by, spot } => (*spot == Spot::Column || flat(input)) && by.iter().all(flat),
        }
    }

    fn spline_is_flat(&self, spline: usize) -> bool {
        let spline = &self.program.splines[spline];
        self.program.nodes[spline.coordinate as usize].flat
            && spline.values.iter().all(|value| if let SplineValue::Spline(inner) = value { self.spline_is_flat(*inner) } else { true })
    }

    pub fn compile(&mut self, json: &Value, spot: Spot) -> Result<Id> {
        match json {
            Value::Number(value) => Ok(self.push(Step::Constant(value.as_f64().unwrap_or(0.0) as f32))),
            Value::String(name) => {
                let key = (name.clone(), spot);

                if let Some(&id) = self.known.get(&key) {
                    return Ok(id);
                }

                let function = self.functions.get(name).ok_or_else(|| format!("there is no formula called {name}"))?;
                let id = self.compile(function, spot)?;
                self.known.insert(key, id);
                Ok(id)
            }
            Value::Object(object) => {
                let kind = object.get("type").and_then(Value::as_str).ok_or("a formula has no type")?;
                self.object(kind, object, spot)
            }
            _ => Err(format!("this is not a formula: {json}")),
        }
    }

    fn part(&mut self, object: &Map<String, Value>, name: &str, spot: Spot) -> Result<Id> {
        self.compile(object.get(name).ok_or_else(|| format!("a formula has no {name}"))?, spot)
    }

    /// The first of some names that is there, because newer versions of the game renamed many of them.
    fn any(&mut self, object: &Map<String, Value>, names: &[&str], spot: Spot) -> Result<Id> {
        self.part(object, names.iter().find(|&&name| object.contains_key(name)).unwrap_or(&names[0]), spot)
    }

    /// Gradients to the side, and ones that start again. Zero is where they start, and one where they end.
    fn gradient(&mut self, object: &Map<String, Value>, spot: Spot) -> Result<Id> {
        let axis = object.get("axis").and_then(Value::as_str).and_then(|axis| "xyz".find(axis)).ok_or("unknown axis")?;
        let (start, end) = (number(object, "from_coordinate")?, number(object, "to_coordinate")?);
        let (from, to) = (number(object, "from_value")? as f32, number(object, "to_value")? as f32);
        let place = self.push(Step::Coordinate { axis: axis as u8, spot });
        let place = self.push(Step::Linear(place, 1.0, -start as f32));
        let part = self.push(Step::Linear(place, (1.0 / (end - start)) as f32, 0.0));

        let part = match object.get("tiling").and_then(Value::as_str).unwrap_or("clamp_to_edge") {
            "clamp_to_edge" => self.push(Step::Clamp(part, 0.0, 1.0)),
            "repeat" => self.fraction(part),
            "mirrored_repeat" => {
                let half = self.push(Step::Linear(part, 0.5, 0.0));
                let half = self.fraction(half);
                let middle = self.push(Step::Linear(half, 2.0, -1.0));
                let middle = self.push(Step::Absolute(middle));
                self.push(Step::Linear(middle, -1.0, 1.0))
            }
            other => return Err(format!("gradients of the kind {other} are not supported")),
        };

        Ok(self.push(Step::Linear(part, to - from, from)))
    }

    fn fraction(&mut self, id: Id) -> Id {
        let whole = self.push(Step::Floor(id));
        let less = self.push(Step::Linear(whole, -1.0, 0.0));
        self.push(Step::Add(id, less))
    }

    fn object(&mut self, kind: &str, object: &Map<String, Value>, spot: Spot) -> Result<Id> {
        let short = kind.strip_prefix("minecraft:").unwrap_or(kind);

        if self.simplify.is_some() && short.starts_with("shift_") {
            return Ok(self.push(Step::Constant(0.0)));
        }

        let offset = if object.contains_key("noise") { "noise" } else { "argument" };
        let step = match short {
            "constant" => Step::Constant(number(object, "argument").or_else(|_| number(object, "value"))? as f32),
            "add" | "sub" | "mul" | "div" | "min" | "max" => {
                let first = self.any(object, &["argument1", "left"], spot)?;
                let second = self.any(object, &["argument2", "right"], spot)?;
                match short {
                    "add" => Step::Add(first, second),
                    "sub" => {
                        let less = self.push(Step::Linear(second, -1.0, 0.0));
                        Step::Add(first, less)
                    }
                    "mul" => Step::Multiply(first, second),
                    "div" => {
                        let part = self.push(Step::Inverse(second));
                        Step::Multiply(first, part)
                    }
                    "min" => Step::Least(first, second),
                    _ => Step::Most(first, second),
                }
            }
            "abs" => Step::Absolute(self.any(object, INPUT, spot)?),
            "square" => Step::Square(self.any(object, INPUT, spot)?),
            "cube" => Step::Cube(self.any(object, INPUT, spot)?),
            "half_negative" => Step::ShrinkNegative(self.any(object, INPUT, spot)?, 0.5),
            "quarter_negative" => Step::ShrinkNegative(self.any(object, INPUT, spot)?, 0.25),
            "squeeze" => Step::Squeeze(self.any(object, INPUT, spot)?),
            "lithostitched:sqrt" | "sqrt" => Step::Root(self.any(object, INPUT, spot)?),
            "tectonic:invert" | "invert" | "reciprocal" => Step::Inverse(self.any(object, INPUT, spot)?),
            "negate" => Step::Linear(self.any(object, INPUT, spot)?, -1.0, 0.0),
            // Written out, because it does not stop at the ends.
            "lerp" => {
                let (part, first, second) = (self.part(object, "alpha", spot)?, self.part(object, "first", spot)?, self.part(object, "second", spot)?);
                let less = self.push(Step::Linear(first, -1.0, 0.0));
                let way = self.push(Step::Add(second, less));
                let gone = self.push(Step::Multiply(part, way));
                Step::Add(first, gone)
            }
            "lithostitched:mix" => Step::Mix(self.part(object, "input", spot)?, self.part(object, "argument1", spot)?, self.part(object, "argument2", spot)?),
            "lithostitched:sin" => Step::Sine(self.any(object, INPUT, spot)?),
            "lithostitched:cos" => Step::Cosine(self.any(object, INPUT, spot)?),
            "lithostitched:floor" => Step::Floor(self.any(object, INPUT, spot)?),
            "lithostitched:ceil" => Step::Ceiling(self.any(object, INPUT, spot)?),
            "clamp" => Step::Clamp(self.part(object, "input", spot)?, number(object, "min")? as f32, number(object, "max")? as f32),
            "interpolated" | "upscale" | "cache" | "cache_2d" | "cache_once" | "cache_all_in_cell" | "blend_density" => return self.any(object, INPUT, spot),
            "flat_cache" => return self.any(object, INPUT, Spot::Column),
            "slice" if is_text(object, "axis", "y") && number(object, "coordinate")? == 0.0 => return self.part(object, "input", Spot::Column),
            "blend_alpha" => Step::Constant(1.0),
            "blend_offset" | "beardifier" => Step::Constant(0.0),
            "lithostitched:axis" => {
                let axis = object.get("axis").and_then(Value::as_str).and_then(|axis| "xyz".find(axis)).ok_or("unknown axis")?;
                Step::Coordinate { axis: axis as u8, spot }
            }
            "gradient" if !is_text(object, "axis", "y") || object.contains_key("tiling") && !is_text(object, "tiling", "clamp_to_edge") => {
                return self.gradient(object, spot);
            }
            "y_clamped_gradient" | "gradient" => {
                let (from_y, to_y) = if short == "gradient" { ("from_coordinate", "to_coordinate") } else { ("from_y", "to_y") };
                let (from_y, to_y) = (number(object, from_y)?, number(object, to_y)?);
                let (from, to) = (number(object, "from_value")?, number(object, "to_value")?);

                if spot == Spot::Column {
                    Step::Constant((from + ((0.0 - from_y) / (to_y - from_y)).clamp(0.0, 1.0) * (to - from)) as f32)
                } else {
                    Step::Gradient { from_y, to_y, from, to }
                }
            }
            "noise" | "shifted_noise" => {
                let shift = self.shifts(object, spot)?;
                Step::Noise { noise: self.noise(object, "noise")?, scale_xz: or_number(object, "xz_scale", 1.0), scale_y: or_number(object, "y_scale", 1.0), shift, spot, mask: u32::MAX }
            }
            "shift_a" => Step::Shift { noise: self.noise(object, offset)?, order: [Some(0), None, Some(2)], spot },
            "shift_b" => Step::Shift { noise: self.noise(object, offset)?, order: [Some(2), Some(0), None], spot },
            "shift" => Step::Shift { noise: self.noise(object, offset)?, order: [Some(0), Some(1), Some(2)], spot },
            "weird_scaled_sampler" => Step::Rarity {
                noise: self.noise(object, "noise")?,
                input: self.part(object, "input", spot)?,
                wide: object.get("rarity_value_mapper").and_then(Value::as_str) == Some("type_2"),
                spot,
            },
            "old_blended_noise" => {
                let shape = BlendedShape {
                    xz_scale: number(object, "xz_scale")?,
                    y_scale: number(object, "y_scale")?,
                    xz_factor: number(object, "xz_factor")?,
                    y_factor: number(object, "y_factor")?,
                    smear: number(object, "smear_scale_multiplier")?,
                };
                let known = self.program.blended.iter().position(|other| *other == shape).unwrap_or_else(|| {
                    self.program.blended.push(shape);
                    self.program.blended.len() - 1
                });
                Step::Blended { shape: known, spot }
            }
            "interval_select" => {
                let input = self.part(object, "input", spot)?;
                let limits: Vec<f32> = list(object, "thresholds")?.iter().filter_map(Value::as_f64).map(|limit| limit as f32).collect();
                let choices = list(object, "functions")?;

                if limits.is_empty() || choices.len() != limits.len() + 1 {
                    return Err("a formula has the wrong number of choices".into());
                }

                let mut found = self.compile(&choices[limits.len()], spot)?;

                for (i, &high) in limits.iter().enumerate().skip(1).rev() {
                    let inside = self.compile(&choices[i], spot)?;
                    found = self.push(Step::Range { input, low: limits[i - 1], high, inside, outside: found });
                }

                Step::Range { input, low: f32::NEG_INFINITY, high: limits[0], inside: self.compile(&choices[0], spot)?, outside: found }
            }
            "lithostitched:shift" => {
                // The place that this leads to is an exact one, whatever the start was.
                let input = self.part(object, "input", Spot::Here)?;
                let mut by = [0; 3];

                for (by, name) in by.iter_mut().zip(["shift_x", "shift_y", "shift_z"]) {
                    *by = if object.contains_key(name) { self.part(object, name, spot)? } else { self.push(Step::Constant(0.0)) };
                }

                if spot == Spot::Here && by.iter().all(|&id| self.constant_of(id) == Some(0.0)) {
                    return Ok(input);
                }

                Step::Moved { input, by, spot }
            }
            "lithostitched:cellular" => self.cells(object, spot)?,
            "lithostitched:fast_noise" => {
                let shift = self.shifts(object, spot)?;
                Step::Fast { noise: self.fast_noise(object)?, scale_xz: or_number(object, "xz_scale", 1.0), scale_y: or_number(object, "y_scale", 1.0), shift, spot, mask: u32::MAX }
            }
            "range_choice" => Step::Range {
                input: self.part(object, "input", spot)?,
                low: number(object, "min_inclusive")? as f32,
                high: number(object, "max_exclusive")? as f32,
                inside: self.part(object, "when_in_range", spot)?,
                outside: self.part(object, "when_out_of_range", spot)?,
            },
            "spline" => match self.spline(object.get("spline").ok_or("a spline is empty")?, spot)? {
                SplineValue::Constant(value) => Step::Constant(value),
                SplineValue::Spline(spline) => Step::Spline { spline },
            },
            _ => return Err(format!("formulas of the kind {kind} are not supported")),
        };
        Ok(self.push(step))
    }

    fn shifts(&mut self, object: &Map<String, Value>, spot: Spot) -> Result<[Option<Id>; 3]> {
        let mut shift = [None; 3];

        for (shift, name) in shift.iter_mut().zip(["shift_x", "shift_y", "shift_z"]) {
            if object.contains_key(name) {
                let id = self.part(object, name, spot)?;
                *shift = Some(id).filter(|&id| self.constant_of(id) != Some(0.0));
            }
        }

        Ok(shift)
    }

    fn fast_noise(&mut self, object: &Map<String, Value>) -> Result<usize> {
        let config = match object.get("config") {
            Some(Value::String(name)) => self.fast.and_then(|all| all.get(name)).ok_or_else(|| format!("there is no fast noise called {name}"))?,
            Some(own) => own,
            None => return Err("a fast noise has no settings".into()),
        };
        let config = config.as_object().ok_or("a fast noise has no settings")?;
        let text = |name: &str| config.get(name).and_then(Value::as_str);
        let kind = match text("type").map(|kind| kind.strip_prefix("lithostitched:").unwrap_or(kind)) {
            Some("perlin") => FastKind::Perlin,
            Some("simplex") => FastKind::Simplex,
            Some("cellular") => FastKind::Cells {
                metric: match text("distance_function") {
                    Some("euclidean") => FastMetric::Straight,
                    Some("euclidean_squared") => FastMetric::Squared,
                    Some("manhattan") => FastMetric::Manhattan,
                    Some("hybrid") => FastMetric::Hybrid,
                    other => return Err(format!("distances of the kind {other:?} are not supported")),
                },
                wanted: match text("return_type") {
                    Some("cell_value") => Wanted::Value,
                    Some("distance") => Wanted::First,
                    Some("distance_2") => Wanted::Second,
                    Some("distance_2_add") => Wanted::Sum,
                    Some("distance_2_sub") => Wanted::Difference,
                    Some("distance_2_mul") => Wanted::Product,
                    Some("distance_2_div") => Wanted::Quotient,
                    other => return Err(format!("cells of the kind {other:?} are not supported")),
                },
                jitter: number(config, "jitter")? as f32,
            },
            other => return Err(format!("fast noises of the kind {other:?} are not supported")),
        };
        let fractal = match text("fractal_type") {
            None | Some("none") => Fractal::None,
            Some("fbm") => Fractal::Sum,
            Some("ridged") => Fractal::Ridged,
            Some("ping_pong") => Fractal::PingPong,
            Some(other) => return Err(format!("fractals of the kind {other} are not supported")),
        };
        let shape = FastShape {
            kind,
            fractal,
            frequency: number(config, "frequency")? as f32,
            salt: or_number(config, "salt", 0.0) as i32,
            octaves: if fractal == Fractal::None { 1 } else { or_number(config, "octaves", 3.0) as u32 },
            lacunarity: or_number(config, "lacunarity", 2.0) as f32,
            gain: or_number(config, "gain", 0.5) as f32,
        };
        if !(1..=30).contains(&shape.octaves) {
            return Err("a fast noise has the wrong number of octaves".into());
        }

        Ok(self.program.fast.iter().position(|other| *other == shape).unwrap_or_else(|| {
            self.program.fast.push(shape);
            self.program.fast.len() - 1
        }))
    }

    fn cells(&mut self, object: &Map<String, Value>, spot: Spot) -> Result<Step> {
        let grid = object.get("grid_dimensions").and_then(Value::as_object).ok_or("cells have no size")?;
        let wanted = match object.get("return_type").and_then(Value::as_str) {
            Some("cell_value") => Wanted::Value,
            Some("distance_1") => Wanted::First,
            Some("distance_2") => Wanted::Second,
            Some("distance_2_add") => Wanted::Sum,
            Some("distance_2_sub") => Wanted::Difference,
            Some("distance_2_mul") => Wanted::Product,
            Some("distance_2_div") => Wanted::Quotient,
            other => return Err(format!("cells of the kind {other:?} are not supported")),
        };
        let metric = match object.get("metric").and_then(Value::as_str) {
            None | Some("euclidean") => Metric::Straight,
            Some("euclidean_squared") => Metric::Squared,
            Some("manhattan") => Metric::Manhattan,
            Some("chebyshev") => Metric::Chebyshev,
            Some(other) => return Err(format!("distances of the kind {other} are not supported")),
        };
        let mut condition = None;
        let mut otherwise = 0.0;

        // The random number of a cell does not follow the condition.
        if let Some(limits) = object.get("condition").and_then(Value::as_object).filter(|_| wanted != Wanted::Value) {
            let range = limits.get("range").ok_or("a condition has no range")?;
            let end = |i: usize, name: &str| range.as_f64().or_else(|| range.get(i)?.as_f64()).or_else(|| range.get(name)?.as_f64()).ok_or("a condition has no range");
            condition = Some((self.part(limits, "function", Spot::Here)?, end(0, "min_inclusive")? as f32, end(1, "max_inclusive")? as f32));
            otherwise = number(limits, "fallback_value")? as f32;
        }

        let shape = CellShape {
            width: number(grid, "horizontal")? as i32,
            height: number(grid, "vertical")? as i32,
            jitter: number(object, "jitter")? as f32,
            metric,
            salt: number(object, "salt")? as i32,
            spot,
            condition,
        };

        if shape.width <= 0 || shape.height < 0 {
            return Err("cells have the wrong size".into());
        }

        let known = self.program.cells.iter().position(|other| *other == shape).unwrap_or_else(|| {
            self.program.cells.push(shape);
            self.program.cells.len() - 1
        });
        Ok(Step::Cells { cells: known, wanted, otherwise })
    }

    fn spline(&mut self, json: &Value, spot: Spot) -> Result<SplineValue> {
        if let Some(value) = json.as_f64() {
            return Ok(SplineValue::Constant(value as f32));
        }

        // The same spline often returns at many places inside of others.
        let key = (json.to_string(), spot);

        if let Some(&known) = self.spline_ids.get(&key) {
            return Ok(SplineValue::Spline(known));
        }

        let object = json.as_object().ok_or("this is not a spline")?;
        let coordinate = self.part(object, "coordinate", spot)?;
        let points = object.get("points").and_then(Value::as_array).ok_or("a spline has no points")?;
        let mut spline = Spline { coordinate, locations: Vec::new(), values: Vec::new(), slopes: Vec::new(), parts: Vec::new(), has_splines: false, in_order: true, flat: false };

        for point in points {
            let point = point.as_object().ok_or("this is not a point of a spline")?;
            spline.locations.push(number(point, "location")? as f32);
            spline.slopes.push(number(point, "derivative")? as f32);
            spline.values.push(self.spline(point.get("value").ok_or("a point has no value")?, spot)?);
        }

        spline.find_parts();
        spline.in_order = spline.locations.is_sorted();
        spline.has_splines = spline.values.iter().any(|value| matches!(value, SplineValue::Spline(_)));
        self.program.splines.push(spline);
        let id = self.program.splines.len() - 1;
        self.program.splines[id].flat = self.spline_is_flat(id);
        self.spline_ids.insert(key, id);
        Ok(SplineValue::Spline(id))
    }

    fn noise(&mut self, object: &Map<String, Value>, name: &str) -> Result<usize> {
        let id = object.get(name).and_then(Value::as_str).ok_or("noises without a name are not supported")?;

        if let Some(&known) = self.noise_ids.get(id) {
            return Ok(known);
        }

        let noise = self.noises.get(id).and_then(Value::as_object).ok_or_else(|| format!("there is no noise called {id}"))?;
        let seed_name = noise.get("seed_name").and_then(Value::as_str).ok_or("a noise has no seed")?;
        let shape = if noise.contains_key("base_octave") {
            let count = or_number(noise, "octave_count", 1.0) as usize;
            let weights: Vec<f64> = noise.get("amplitude_modifiers").and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_f64).collect();
            let weights = if weights.is_empty() { vec![1.0; count] } else { weights };
            let normalize = match noise.get("normalize") {
                Some(Value::Bool(false)) => Normalize::Never,
                Some(Value::String(_)) => Normalize::Legacy,
                _ => Normalize::Always,
            };
            NoiseShape::newer(seed_name, number(noise, "base_octave")? as i32, or_number(noise, "base_amplitude", 1.0), &weights, normalize)
        } else {
            let amplitudes: Vec<f64> = list(noise, "amplitudes")?.iter().filter_map(Value::as_f64).collect();
            NoiseShape::new(seed_name, number(noise, "first_octave")? as i32, &amplitudes)
        };
        self.program.noises.push(match self.simplify {
            Some(smallest) => shape.simplified(smallest),
            None => shape,
        });
        self.noise_ids.insert(id.to_owned(), self.program.noises.len() - 1);
        Ok(self.program.noises.len() - 1)
    }
}
