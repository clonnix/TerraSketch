//! Runs a program for the world of one seed.

use crate::cells::{Nearest, Wanted};
use crate::noise::{LANES, Lanes, Octave, Places, lerp};
use crate::program::{Id, Program, Spline, SplineValue, Spot, Step};
use crate::random::{Positions, Xoroshiro};

/// Keeps everything that was calculated for a world. One thread uses the same one for one seed after another, so
/// nothing has to be allocated for a new seed.
pub struct World<'a> {
    program: &'a Program,
    positions: Positions,
    octaves: Vec<Octave>,
    /// The number of the seed that a noise was last shuffled for.
    shuffled: Vec<u32>,
    turn: u32,
    values: Vec<Lanes>,
    /// For which places a value was calculated.
    known: Vec<u32>,
    /// Between which numbers a value has to be, for places where only that was needed.
    ranges: Vec<(Lanes, Lanes)>,
    ranges_known: Vec<u32>,
    /// The closest points of every grid, and for which places.
    nearest: Vec<([Nearest; LANES], u32)>,
    seed: i64,
    column: u32,
    batch: u32,
    stamp: u32,
    x: Places,
    y: Places,
    z: Places,
    column_x: Places,
    column_z: Places,
}

const FLAT: Places = [0.0; LANES];

/// One bit for every place.
pub type Mask = u8;
pub const NONE: Mask = 0;
pub const ALL: Mask = u8::MAX;

#[inline(always)]
fn mask(test: impl Fn(usize) -> bool) -> Mask {
    (0..LANES).fold(0, |mask, lane| mask | Mask::from(test(lane)) << lane)
}

impl<'a> World<'a> {
    pub fn new(program: &'a Program) -> Self {
        Self {
            program,
            positions: Xoroshiro::of_seed(0).fork(),
            octaves: vec![Octave::EMPTY; program.octaves],
            shuffled: vec![0; program.spaces.len()],
            turn: 0,
            values: vec![[0.0; LANES]; program.nodes.len()],
            known: vec![0; program.nodes.len()],
            ranges: vec![([0.0; LANES], [0.0; LANES]); program.nodes.len()],
            ranges_known: vec![0; program.nodes.len()],
            nearest: vec![([Nearest::default(); LANES], 0); program.cells.len()],
            seed: 0,
            column: 0,
            batch: 0,
            stamp: 0,
            x: FLAT,
            y: FLAT,
            z: FLAT,
            column_x: FLAT,
            column_z: FLAT,
        }
    }

    pub fn open(&mut self, seed: i64) {
        self.seed = seed;
        self.positions = Xoroshiro::of_seed(seed).fork();
        self.turn = self.turn.wrapping_add(1);

        if self.turn == 0 {
            self.shuffled.fill(0);
            self.turn = 1;
        }
    }

    fn next_stamp(&mut self) -> u32 {
        if self.stamp == u32::MAX {
            self.known.fill(0);
            self.nearest.iter_mut().for_each(|nearest| nearest.1 = 0);
            self.ranges_known.fill(0);
            self.stamp = 0;
        }

        self.stamp += 1;
        self.stamp
    }

    /// Goes to other columns, all at the same height.
    pub fn go_to(&mut self, x: &[i32; LANES], y: i32, z: &[i32; LANES]) {
        self.x = x.map(f64::from);
        self.z = z.map(f64::from);
        self.column_x = x.map(|x| f64::from(x & !3));
        self.column_z = z.map(|z| f64::from(z & !3));
        self.y = [f64::from(y); LANES];
        self.column = self.next_stamp();
        self.batch = self.column;
    }

    /// Goes to other heights in the same columns.
    pub fn climb_to(&mut self, y: &[i32; LANES]) {
        self.y = y.map(f64::from);
        self.batch = self.next_stamp();
    }

    /// Calculates a formula at the current places.
    pub fn get(&mut self, id: Id) -> Lanes {
        let node = &self.program.nodes[id as usize];
        let stamp = if node.flat { self.column } else { self.batch };

        if self.known[id as usize] == stamp {
            return self.values[id as usize];
        }

        let result = self.calculate(&node.step);
        self.values[id as usize] = result;
        self.known[id as usize] = stamp;
        result
    }

    /// Between which numbers the result is, without calculating any noise that is different for every height. That is
    /// already enough to tell that high places are air.
    pub fn range(&mut self, id: Id) -> (Lanes, Lanes) {
        let program = self.program;
        let node = &program.nodes[id as usize];
        let stamp = if node.flat { self.column } else { self.batch };

        if node.flat || self.known[id as usize] == stamp {
            let value = self.get(id);
            return (value, value);
        }

        if self.ranges_known[id as usize] == stamp {
            return self.ranges[id as usize];
        }

        let result = self.estimate_range(&node.step).unwrap_or(([node.low; LANES], [node.high; LANES]));
        self.ranges[id as usize] = result;
        self.ranges_known[id as usize] = stamp;
        result
    }

    fn estimate_range(&mut self, step: &Step) -> Option<(Lanes, Lanes)> {
        let each = |(low, high): (Lanes, Lanes), change: &dyn Fn(f32) -> f32| (low.map(change), high.map(change));
        let both = |a: (Lanes, Lanes), b: (Lanes, Lanes), combine: fn(f32, f32) -> f32| {
            (std::array::from_fn(|lane| combine(a.0[lane], b.0[lane])), std::array::from_fn(|lane| combine(a.1[lane], b.1[lane])))
        };
        Some(match *step {
            Step::Gradient { .. } | Step::Coordinate { .. } => {
                let value = self.calculate(step);
                (value, value)
            }
            Step::Add(a, b) => both(self.range(a), self.range(b), |a, b| a + b),
            Step::Least(a, b) => both(self.range(a), self.range(b), f32::min),
            Step::Most(a, b) => both(self.range(a), self.range(b), f32::max),
            Step::Linear(a, factor, extra) => {
                let (low, high) = each(self.range(a), &|value| value * factor + extra);
                if factor < 0.0 { (high, low) } else { (low, high) }
            }
            Step::Multiply(a, b) => {
                let (a, b) = (self.range(a), self.range(b));
                let mut result = ([0.0; LANES], [0.0; LANES]);

                for lane in 0..LANES {
                    let ends = [a.0[lane] * b.0[lane], a.0[lane] * b.1[lane], a.1[lane] * b.0[lane], a.1[lane] * b.1[lane]];

                    // Nothing times infinity is not a number.
                    if ends.iter().any(|end| end.is_nan()) {
                        (result.0[lane], result.1[lane]) = (f32::NEG_INFINITY, f32::INFINITY);
                    } else {
                        result.0[lane] = ends.iter().copied().fold(f32::INFINITY, f32::min);
                        result.1[lane] = ends.iter().copied().fold(f32::NEG_INFINITY, f32::max);
                    }
                }

                result
            }
            Step::ShrinkNegative(a, factor) => each(self.range(a), &|value| if value > 0.0 { value } else { value * factor }),
            Step::Squeeze(a) => each(self.range(a), &|value| {
                let value = value.clamp(-1.0, 1.0);
                value / 2.0 - value * value * value / 24.0
            }),
            Step::Cube(a) => each(self.range(a), &|value| value * value * value),
            Step::Clamp(a, least, most) => each(self.range(a), &|value| value.max(least).min(most)),
            Step::Absolute(a) => {
                let (low, high) = self.range(a);
                (std::array::from_fn(|lane| if low[lane] <= 0.0 && high[lane] >= 0.0 { 0.0 } else { low[lane].abs().min(high[lane].abs()) }),
                 std::array::from_fn(|lane| low[lane].abs().max(high[lane].abs())))
            }
            Step::Range { input, low, high, inside, outside } => {
                let input = self.range(input);
                let surely = mask(|lane| input.0[lane] >= low && input.1[lane] < high);
                let never = mask(|lane| input.1[lane] < low || input.0[lane] >= high);
                let inside = if never == ALL { None } else { Some(self.range(inside)) };
                let outside = if surely == ALL { None } else { Some(self.range(outside)) };
                match (inside, outside) {
                    (Some(inside), Some(outside)) => (
                        std::array::from_fn(|lane| match (surely >> lane & 1, never >> lane & 1) {
                            (1, _) => inside.0[lane],
                            (_, 1) => outside.0[lane],
                            _ => inside.0[lane].min(outside.0[lane]),
                        }),
                        std::array::from_fn(|lane| match (surely >> lane & 1, never >> lane & 1) {
                            (1, _) => inside.1[lane],
                            (_, 1) => outside.1[lane],
                            _ => inside.1[lane].max(outside.1[lane]),
                        }),
                    ),
                    (Some(only), None) | (None, Some(only)) => only,
                    (None, None) => return None,
                }
            }
            _ => return None,
        })
    }

    /// Whether a formula is above zero, with as little work as possible.
    pub fn is_positive(&mut self, id: Id) -> Mask {
        let (low, high) = self.range(id);
        let sure = mask(|lane| low[lane] > 0.0);
        let maybe = mask(|lane| high[lane] > 0.0) & !sure;
        if maybe == NONE { sure } else { sure | self.is_above(id, &[0.0; LANES], maybe) }
    }

    /// Whether the result of a formula is above a limit, for the chosen places. This is a lot less work than
    /// calculating it, because the game's formulas combine many things that often do not matter: far above the ground,
    /// it is air no matter where the caves are.
    pub fn is_above(&mut self, id: Id, limit: &Lanes, chosen: Mask) -> Mask {
        let program = self.program;
        let node = &program.nodes[id as usize];
        let sure = mask(|lane| node.low > limit[lane]) & chosen;
        let maybe = mask(|lane| node.high > limit[lane]) & chosen & !sure;

        if maybe == NONE {
            return sure;
        }

        let stamp = if node.flat { self.column } else { self.batch };

        // The places could have been narrowed down since the start.
        if !node.flat && self.ranges_known[id as usize] == stamp {
            let (low, high) = self.ranges[id as usize];
            let certain = mask(|lane| low[lane] > limit[lane]) & maybe;
            let open = mask(|lane| high[lane] > limit[lane]) & maybe & !certain;

            if open != maybe {
                return sure | certain | if open == NONE { NONE } else { self.is_above(id, limit, open) };
            }
        }

        if self.known[id as usize] != stamp {
            match node.step {
                Step::Least(a, b) => {
                    let (easy, hard) = self.easy_first(a, b);
                    let left = self.is_above(easy, limit, maybe);
                    return sure | self.is_above(hard, limit, left);
                }
                Step::Most(a, b) => {
                    let (easy, hard) = self.easy_first(a, b);
                    let found = self.is_above(easy, limit, maybe);
                    return sure | found | self.is_above(hard, limit, maybe & !found);
                }
                Step::Linear(a, factor, extra) if factor > 0.0 => return sure | self.is_above(a, &limit.map(|limit| (limit - extra) / factor), maybe),
                Step::Squeeze(a) if *limit == [0.0; LANES] => return sure | self.is_above(a, limit, maybe),
                Step::ShrinkNegative(a, factor) => return sure | self.is_above(a, &limit.map(|limit| if limit < 0.0 { limit / factor } else { limit }), maybe),
                Step::Cube(a) => return sure | self.is_above(a, &limit.map(f32::cbrt), maybe),
                Step::Clamp(a, ..) => return sure | self.is_above(a, limit, maybe),
                Step::Add(a, b) => {
                    let (easy, hard) = self.easy_first(a, b);
                    let first = self.get(easy);
                    return sure | self.is_above(hard, &std::array::from_fn(|lane| limit[lane] - first[lane]), maybe);
                }
                Step::Multiply(a, b) => {
                    let (easy, hard) = self.easy_first(a, b);
                    let first = self.get(easy);
                    let zero = mask(|lane| first[lane] == 0.0);
                    let positive = mask(|lane| first[lane] > 0.0);

                    if maybe & !(zero | positive) == NONE {
                        let still = sure | maybe & zero & mask(|lane| limit[lane] < 0.0);
                        return still | self.is_above(hard, &std::array::from_fn(|lane| limit[lane] / first[lane]), maybe & positive);
                    }
                }
                Step::Range { input, low, high, inside, outside } => {
                    // Exactly at an end this can be wrong, which never happens with noise.
                    let mut fits = maybe & !self.is_above(input, &[high; LANES], maybe);

                    if low > program.nodes[input as usize].low {
                        fits = self.is_above(input, &[low; LANES], fits);
                    }

                    return sure | self.is_above(inside, limit, fits) | self.is_above(outside, limit, maybe & !fits);
                }
                _ => {}
            }
        }

        let values = self.get(id);
        sure | mask(|lane| values[lane] > limit[lane]) & maybe
    }

    fn easy_first(&self, a: Id, b: Id) -> (Id, Id) {
        if self.program.nodes[a as usize].work <= self.program.nodes[b as usize].work { (a, b) } else { (b, a) }
    }

    fn calculate(&mut self, step: &Step) -> Lanes {
        match *step {
            Step::Constant(value) => [value; LANES],
            Step::Add(a, b) => self.both(a, b, |a, b| a + b),
            Step::Multiply(a, b) => self.both(a, b, |a, b| a * b),
            Step::Least(a, b) => self.both(a, b, f32::min),
            Step::Most(a, b) => self.both(a, b, f32::max),
            Step::Linear(a, factor, extra) => self.get(a).map(|a| a * factor + extra),
            Step::Absolute(a) => self.get(a).map(f32::abs),
            Step::Square(a) => self.get(a).map(|a| a * a),
            Step::Cube(a) => self.get(a).map(|a| a * a * a),
            Step::ShrinkNegative(a, factor) => self.get(a).map(|a| if a > 0.0 { a } else { a * factor }),
            Step::Squeeze(a) => self.get(a).map(|a| {
                let a = a.clamp(-1.0, 1.0);
                a / 2.0 - a * a * a / 24.0
            }),
            Step::Clamp(a, low, high) => self.get(a).map(|a| a.max(low).min(high)),
            Step::Root(a) => self.get(a).map(|a| a.abs().sqrt().copysign(a)),
            Step::Inverse(a) => self.get(a).map(f32::recip),
            Step::Mix(input, from, to) => {
                let (t, from, to) = (self.get(input), self.get(from), self.get(to));
                std::array::from_fn(|lane| lerp(t[lane].clamp(0.0, 1.0), from[lane], to[lane]))
            }
            Step::Sine(a) => self.get(a).map(f32::sin),
            Step::Cosine(a) => self.get(a).map(f32::cos),
            Step::Floor(a) => self.get(a).map(f32::floor),
            Step::Ceiling(a) => self.get(a).map(f32::ceil),
            Step::Coordinate { axis, spot } => self.place(spot)[axis as usize].map(|value| value as f32),
            Step::Gradient { from_y, to_y, from, to } => self.y.map(|y| (from + ((y - from_y) / (to_y - from_y)).clamp(0.0, 1.0) * (to - from)) as f32),
            Step::Noise { noise, scale_xz, scale_y, shift, spot, mask } => {
                let shifts = shift.map(|id| id.map(|id| self.get(id)));
                let mut place = self.place(spot);

                for (axis, scale) in [scale_xz, scale_y, scale_xz].into_iter().enumerate() {
                    for lane in 0..LANES {
                        place[axis][lane] = place[axis][lane] * scale + shifts[axis].map_or(0.0, |shift| f64::from(shift[lane]));
                    }
                }

                if mask & self.program.noises[noise].mask() == 0 {
                    return [0.0; LANES];
                }

                self.prepare(noise);
                let space = &self.octaves[self.program.spaces[noise]..];

                if scale_y == 0.0 && shift[1].is_none() {
                    self.program.noises[noise].flat(space, &place[0], &place[2], mask)
                } else {
                    self.program.noises[noise].at(space, &place[0], &place[1], &place[2], mask)
                }
            }
            Step::Shift { noise, order, spot } => {
                let place = self.place(spot);
                self.noise(noise, &order.map(|axis| axis.map_or(FLAT, |axis| place[axis as usize].map(|value| value * 0.25)))).map(|value| value * 4.0)
            }
            Step::Rarity { noise, input, wide, spot } => {
                let rarity = self.get(input).map(|value| rarity(value, wide));
                let place = self.place(spot).map(|axis| std::array::from_fn(|lane| axis[lane] / f64::from(rarity[lane])));
                let value = self.noise(noise, &place);
                std::array::from_fn(|lane| rarity[lane] * value[lane].abs())
            }
            Step::Blended { shape, spot } => {
                let index = self.program.noises.len() + shape;
                let start = self.program.spaces[index];
                let shape = &self.program.blended[shape];
                let space = start..start + crate::noise::BlendedShape::LEN;

                if self.shuffled[index] != self.turn {
                    self.shuffled[index] = self.turn;
                    shape.shuffle(&self.positions, &mut self.octaves[space.clone()]);
                }

                let [x, y, z] = self.place(spot);
                shape.at(&self.octaves[space], &x, &y, &z)
            }
            Step::Range { input, low, high, inside, outside } => {
                let fits = self.get(input).map(|value| value >= low && value < high);

                // Caves are only calculated where there can be any.
                if fits == [true; LANES] {
                    self.get(inside)
                } else if fits == [false; LANES] {
                    self.get(outside)
                } else {
                    let (inside, outside) = (self.get(inside), self.get(outside));
                    std::array::from_fn(|lane| if fits[lane] { inside[lane] } else { outside[lane] })
                }
            }
            Step::Spline { spline } => std::array::from_fn(|lane| self.spline(spline, lane)),
            Step::Cells { cells, wanted, otherwise } => self.cells(cells, wanted, otherwise),
            Step::Fast { noise, scale_xz, scale_y, shift, spot } => {
                let shifts = shift.map(|id| id.map(|id| self.get(id)));
                let place = self.place(spot);
                let shape = &self.program.fast[noise];
                let scales = [scale_xz, scale_y, scale_xz];
                let mut result = [0.0; LANES];
                let mut last = [f64::NAN; 3];

                for lane in 0..LANES {
                    let at: [f64; 3] = std::array::from_fn(|axis| place[axis][lane] * scales[axis] + shifts[axis].map_or(0.0, |shift| f64::from(shift[lane])));
                    // Often all places are the same column.
                    result[lane] = if at == last { result[lane - 1] } else { shape.at(self.seed, at[0], at[1], at[2]) };
                    last = at;
                }

                result
            }
            Step::Moved { input, by, spot } => {
                let by = by.map(|id| self.get(id));
                let start = self.place(spot);
                let place: [Places; 3] = std::array::from_fn(|axis| std::array::from_fn(|lane| start[axis][lane] + f64::from(by[axis][lane].trunc())));
                self.get_at(input, &place)
            }
        }
    }

    /// Calculates a formula at other places, and comes back.
    fn get_at(&mut self, id: Id, place: &[Places; 3]) -> Lanes {
        let before = (self.x, self.y, self.z, self.column_x, self.column_z, self.column, self.batch);
        let corner = |axis: &Places| axis.map(|value| (value * 0.25).floor() * 4.0);
        [self.x, self.y, self.z] = *place;
        self.column_x = corner(&place[0]);
        self.column_z = corner(&place[2]);
        self.column = self.next_stamp();
        self.batch = self.column;
        let result = self.get(id);
        // What was calculated here belongs to other places, which the numbers that count up already tell.
        (self.x, self.y, self.z, self.column_x, self.column_z, self.column, self.batch) = before;
        result
    }

    fn cells(&mut self, index: usize, wanted: Wanted, otherwise: f32) -> Lanes {
        let shape = &self.program.cells[index];
        let stamp = if shape.height == 0 || shape.spot == Spot::Column { self.column } else { self.batch };

        if self.nearest[index].1 != stamp {
            let [x, y, z] = self.place(shape.spot);
            // Often all places are the same column.
            let mut found = [Nearest::default(); LANES];

            for lane in 0..LANES {
                found[lane] = if lane > 0 && x[lane] == x[lane - 1] && z[lane] == z[lane - 1] && (shape.height == 0 || y[lane] == y[lane - 1]) {
                    found[lane - 1]
                } else {
                    shape.nearest(self.seed, x[lane] as i32, y[lane] as i32, z[lane] as i32)
                };
            }

            self.nearest[index] = (found, stamp);
        }

        let nearest = self.nearest[index].0;
        let mut result = nearest.map(|nearest| wanted.of(&nearest));

        if let Some((condition, low, high)) = shape.condition {
            for (needed, point) in [(wanted.needs_first(), nearest.map(|nearest| nearest.first_point)), (wanted.needs_second(), nearest.map(|nearest| nearest.second_point))] {
                if needed {
                    let values = self.get_at(condition, &std::array::from_fn(|axis| point.map(|point| f64::from(point[axis]))));
                    (0..LANES).filter(|&lane| !(low..=high).contains(&values[lane])).for_each(|lane| result[lane] = otherwise);
                }
            }
        }

        result
    }

    #[inline(always)]
    fn both(&mut self, a: Id, b: Id, combine: impl Fn(f32, f32) -> f32) -> Lanes {
        let (a, b) = (self.get(a), self.get(b));
        std::array::from_fn(|lane| combine(a[lane], b[lane]))
    }

    fn place(&self, spot: Spot) -> [Places; 3] {
        match spot {
            Spot::Here => [self.x, self.y, self.z],
            Spot::Column => [self.column_x, FLAT, self.column_z],
        }
    }

    #[inline(always)]
    /// Shuffles the tables of a noise the first time that something asks for it in this world.
    fn prepare(&mut self, index: usize) {
        let shape = &self.program.noises[index];
        let start = self.program.spaces[index];

        if self.shuffled[index] != self.turn {
            self.shuffled[index] = self.turn;
            shape.shuffle(&self.positions, &mut self.octaves[start..start + shape.len()]);
        }
    }

    fn noise(&mut self, index: usize, place: &[Places; 3]) -> Lanes {
        self.prepare(index);
        self.program.noises[index].at(&self.octaves[self.program.spaces[index]..], &place[0], &place[1], &place[2], u32::MAX)
    }

    fn spline(&mut self, index: usize, lane: usize) -> f32 {
        let program = self.program;
        let spline: &Spline = &program.splines[index];
        let at = self.get(spline.coordinate)[lane];
        let after = spline.locations.partition_point(|&location| location <= at);
        let last = spline.locations.len() - 1;

        if after == 0 || after > last {
            let end = if after == 0 { 0 } else { last };
            return self.spline_value(spline.values[end], lane) + spline.slopes[end] * (at - spline.locations[end]);
        }

        let before = after - 1;
        let width = spline.locations[after] - spline.locations[before];
        let t = (at - spline.locations[before]) / width;
        let from = self.spline_value(spline.values[before], lane);
        let to = self.spline_value(spline.values[after], lane);
        let bend_from = spline.slopes[before] * width - (to - from);
        let bend_to = -spline.slopes[after] * width + (to - from);
        lerp(t, from, to) + t * (1.0 - t) * lerp(t, bend_from, bend_to)
    }

    fn spline_value(&mut self, value: SplineValue, lane: usize) -> f32 {
        match value {
            SplineValue::Constant(value) => value,
            SplineValue::Spline(inner) => self.spline(inner, lane),
        }
    }
}

fn rarity(value: f32, wide: bool) -> f32 {
    let steps: &[(f32, f32)] = if wide { &[(-0.75, 0.5), (-0.5, 0.75), (0.5, 1.0), (0.75, 2.0)] } else { &[(-0.5, 0.75), (0.0, 1.0), (0.5, 1.5)] };
    steps.iter().find(|(limit, _)| value < *limit).map_or(if wide { 3.0 } else { 2.0 }, |step| step.1)
}
