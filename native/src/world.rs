//! Runs a program for the world of one seed.

use crate::cells::{Nearest, Wanted};
use crate::noise::{BlendedShape, LANES, Lanes, Octave, Places, lerp};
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
    here: Level,
    /// Groups of eight columns that are looked at one after another. What is the same for a whole column is calculated
    /// for all of them at once, as soon as one needs it.
    groups: Vec<Level>,
    /// Some formulas ask for others at another place, which can do the same again. Those must not forget what is known
    /// about this place.
    elsewhere: Vec<Level>,
    depth: usize,
    seed: i64,
    stamp: u32,
    /// The last places where the oldest noises were only calculated as far as needed.
    tried: Vec<u32>,
}

/// Everything that is known about eight places.
struct Level {
    values: Vec<Lanes>,
    /// For which places a value was calculated.
    known: Vec<u32>,
    /// Between which numbers a value has to be, for places where only that was needed.
    ranges: Vec<(Lanes, Lanes)>,
    ranges_known: Vec<u32>,
    splines: Vec<Lanes>,
    splines_known: Vec<u32>,
    /// The closest points of every grid, and for which places.
    nearest: Vec<([Nearest; LANES], u32)>,
    column: u32,
    batch: u32,
    /// Which group and which of its columns this is, if it is one of them.
    chosen: Option<(usize, usize)>,
    x: Places,
    y: Places,
    z: Places,
    column_x: Places,
    column_z: Places,
}

impl Level {
    fn new(program: &Program) -> Self {
        let (nodes, splines) = (program.nodes.len(), program.splines.len());
        Self {
            values: vec![[0.0; LANES]; nodes],
            known: vec![0; nodes],
            ranges: vec![([0.0; LANES], [0.0; LANES]); nodes],
            ranges_known: vec![0; nodes],
            splines: vec![[0.0; LANES]; splines],
            splines_known: vec![0; splines],
            nearest: vec![([Nearest::default(); LANES], 0); program.cells.len()],
            column: 0,
            batch: 0,
            chosen: None,
            x: FLAT,
            y: FLAT,
            z: FLAT,
            column_x: FLAT,
            column_z: FLAT,
        }
    }

    fn forget(&mut self) {
        self.known.fill(0);
        self.ranges_known.fill(0);
        self.splines_known.fill(0);
        self.nearest.iter_mut().for_each(|nearest| nearest.1 = 0);
        self.column = 0;
        self.batch = 0;
    }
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
            here: Level::new(program),
            groups: Vec::new(),
            elsewhere: Vec::new(),
            depth: 0,
            seed: 0,
            stamp: 0,
            tried: vec![0; program.blended.len()],
        }
    }

    pub fn open(&mut self, seed: i64) {
        self.seed = seed;
        // The same places are not the same in another world.
        self.elsewhere.iter_mut().for_each(|level| level.column = 0);
        self.positions = Xoroshiro::of_seed(seed).fork();
        self.turn = self.turn.wrapping_add(1);

        if self.turn == 0 {
            self.shuffled.fill(0);
            self.turn = 1;
        }
    }

    fn next_stamp(&mut self) -> u32 {
        if self.stamp == u32::MAX {
            self.here.forget();
            self.groups.iter_mut().for_each(Level::forget);
            self.elsewhere.iter_mut().for_each(Level::forget);
            self.tried.fill(0);
            self.stamp = 0;
        }

        self.stamp += 1;
        self.stamp
    }

    /// Goes to other columns, all at the same height.
    pub fn go_to(&mut self, x: &[i32; LANES], y: i32, z: &[i32; LANES]) {
        let stamp = self.next_stamp();
        let here = &mut self.here;
        here.x = x.map(f64::from);
        here.z = z.map(f64::from);
        here.column_x = x.map(|x| f64::from(x & !3));
        here.column_z = z.map(|z| f64::from(z & !3));
        here.y = [f64::from(y); LANES];
        here.column = stamp;
        here.batch = stamp;
        here.chosen = None;
    }

    /// Gets ready for eight columns that are looked at one after another.
    pub fn prepare_columns(&mut self, group: usize, x: &[i32; LANES], y: i32, z: &[i32; LANES]) {
        while self.groups.len() <= group {
            self.groups.push(Level::new(self.program));
        }

        std::mem::swap(&mut self.here, &mut self.groups[group]);
        self.go_to(x, y, z);
        std::mem::swap(&mut self.here, &mut self.groups[group]);
    }

    /// Goes to one of these columns, with all eight places in it.
    pub fn choose(&mut self, group: usize, lane: usize) {
        let stamp = self.next_stamp();
        let (here, columns) = (&mut self.here, &self.groups[group]);
        here.x = [columns.x[lane]; LANES];
        here.y = [columns.y[lane]; LANES];
        here.z = [columns.z[lane]; LANES];
        here.column_x = [columns.column_x[lane]; LANES];
        here.column_z = [columns.column_z[lane]; LANES];
        here.column = stamp;
        here.batch = stamp;
        here.chosen = Some((group, lane));
    }

    /// Calculates something for all eight columns, and takes the result of the chosen one.
    #[inline(always)]
    fn for_columns(&mut self, (group, lane): (usize, usize), calculate: impl FnOnce(&mut Self) -> Lanes) -> Lanes {
        std::mem::swap(&mut self.here, &mut self.groups[group]);
        let all = calculate(self);
        std::mem::swap(&mut self.here, &mut self.groups[group]);
        [all[lane]; LANES]
    }

    /// Goes to other heights in the same columns.
    pub fn climb_to(&mut self, y: &[i32; LANES]) {
        self.here.y = y.map(f64::from);
        self.here.batch = self.next_stamp();
    }

    /// Calculates a formula at the current places.
    pub fn get(&mut self, id: Id) -> Lanes {
        let node = &self.program.nodes[id as usize];
        let stamp = if node.flat { self.here.column } else { self.here.batch };

        if self.here.known[id as usize] == stamp {
            return self.here.values[id as usize];
        }

        let result = match self.here.chosen {
            Some(chosen) if node.flat => self.for_columns(chosen, |world| world.get(id)),
            _ => self.calculate(&node.step),
        };
        self.here.values[id as usize] = result;
        self.here.known[id as usize] = stamp;
        result
    }

    /// Between which numbers the result is, without calculating any noise that is different for every height. That is
    /// already enough to tell that high places are air.
    pub fn range(&mut self, id: Id) -> (Lanes, Lanes) {
        let program = self.program;
        let node = &program.nodes[id as usize];
        let stamp = if node.flat { self.here.column } else { self.here.batch };

        if node.flat || self.here.known[id as usize] == stamp {
            let value = self.get(id);
            return (value, value);
        }

        if self.here.ranges_known[id as usize] == stamp {
            return self.here.ranges[id as usize];
        }

        let result = self.estimate_range(&node.step).unwrap_or(([node.low; LANES], [node.high; LANES]));
        self.here.ranges[id as usize] = result;
        self.here.ranges_known[id as usize] = stamp;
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

        let stamp = if node.flat { self.here.column } else { self.here.batch };

        // The places could have been narrowed down since the start.
        if !node.flat && self.here.ranges_known[id as usize] == stamp {
            let (low, high) = self.here.ranges[id as usize];
            let certain = mask(|lane| low[lane] > limit[lane]) & maybe;
            let open = mask(|lane| high[lane] > limit[lane]) & maybe & !certain;

            if open != maybe {
                return sure | certain | if open == NONE { NONE } else { self.is_above(id, limit, open) };
            }
        }

        // All of it is needed for one of eight columns sooner or later.
        if self.here.known[id as usize] != stamp && !(node.flat && self.here.chosen.is_some()) {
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
                Step::Linear(a, factor, extra) if factor < 0.0 => {
                    return sure | !self.is_above(a, &limit.map(|limit| ((limit - extra) / factor).next_down()), maybe) & maybe;
                }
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
                    let negative = mask(|lane| first[lane] < 0.0);
                    let open = maybe & !zero;
                    let still = sure | maybe & zero & mask(|lane| limit[lane] < 0.0);
                    // A negative number turns it around: then the other one has to be below its limit.
                    let limit = std::array::from_fn(|lane| {
                        let limit = limit[lane] / first[lane];
                        if negative >> lane & 1 != 0 { limit.next_down() } else { limit }
                    });
                    return still | (self.is_above(hard, &limit, open) ^ negative) & open;
                }
                Step::Range { input, low, high, inside, outside } => {
                    // Exactly at an end this can be wrong, which never happens with noise.
                    let mut fits = maybe & !self.is_above(input, &[high; LANES], maybe);

                    if low > program.nodes[input as usize].low {
                        fits = self.is_above(input, &[low; LANES], fits);
                    }

                    return sure | self.is_above(inside, limit, fits) | self.is_above(outside, limit, maybe & !fits);
                }
                // Only the first time: after that, it is likely that something else needs the number, too.
                Step::Blended { shape, spot } if !node.flat && self.tried[shape] != stamp => {
                    self.tried[shape] = stamp;
                    let [x, y, z] = self.place(spot);
                    let (shape, space) = self.blended(shape);
                    let around = shape.around(space, &x, &y, &z, limit, maybe);
                    self.here.ranges[id as usize] = around;
                    self.here.ranges_known[id as usize] = stamp;
                    return sure | mask(|lane| around.0[lane] >= limit[lane] && around.1[lane] > limit[lane]) & maybe;
                }
                _ => {}
            }
        }

        let values = self.get(id);
        sure | mask(|lane| values[lane] > limit[lane]) & maybe
    }

    /// The oldest noise, with everything that is random about it.
    fn blended(&mut self, shape: usize) -> (&'a BlendedShape, &[Octave]) {
        let index = self.program.noises.len() + shape;
        let start = self.program.spaces[index];
        let shape = &self.program.blended[shape];
        let space = &mut self.octaves[start..start + BlendedShape::LEN];

        if self.shuffled[index] != self.turn {
            self.shuffled[index] = self.turn;
            shape.shuffle(&self.positions, space);
        }

        (shape, space)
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
            Step::Gradient { from_y, to_y, from, to } => self.here.y.map(|y| (from + ((y - from_y) / (to_y - from_y)).clamp(0.0, 1.0) * (to - from)) as f32),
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
                let [x, y, z] = self.place(spot);
                let (shape, space) = self.blended(shape);
                shape.at(space, &x, &y, &z)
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
            Step::Spline { spline } => self.spline(spline),
            Step::Cells { cells, wanted, otherwise } => self.cells(cells, wanted, otherwise),
            Step::Fast { noise, scale_xz, scale_y, shift, spot, mask } => {
                let shifts = shift.map(|id| id.map(|id| self.get(id)));
                let place = self.place(spot);
                let scales = [scale_xz, scale_y, scale_xz];
                let at = std::array::from_fn(|axis| std::array::from_fn(|lane| place[axis][lane] * scales[axis] + shifts[axis].map_or(0.0, |shift| f64::from(shift[lane]))));
                self.program.fast[noise].at(self.seed, &at, mask)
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
        if self.elsewhere.len() == self.depth {
            self.elsewhere.push(Level::new(self.program));
        }

        std::mem::swap(&mut self.here, &mut self.elsewhere[self.depth]);
        self.depth += 1;

        // Often several formulas are needed at the same places.
        if self.here.column == 0 || [self.here.x, self.here.y, self.here.z] != *place {
            let corner = |axis: &Places| axis.map(|value| (value * 0.25).floor() * 4.0);
            let stamp = self.next_stamp();
            let here = &mut self.here;
            [here.x, here.y, here.z] = *place;
            here.column_x = corner(&place[0]);
            here.column_z = corner(&place[2]);
            here.column = stamp;
            here.batch = stamp;
        }

        let result = self.get(id);
        self.depth -= 1;
        std::mem::swap(&mut self.here, &mut self.elsewhere[self.depth]);
        result
    }

    fn cells(&mut self, index: usize, wanted: Wanted, otherwise: f32) -> Lanes {
        let shape = &self.program.cells[index];
        let stamp = if shape.height == 0 || shape.spot == Spot::Column { self.here.column } else { self.here.batch };

        if self.here.nearest[index].1 != stamp {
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

            self.here.nearest[index] = (found, stamp);
        }

        let nearest = self.here.nearest[index].0;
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
            Spot::Here => [self.here.x, self.here.y, self.here.z],
            Spot::Column => [self.here.column_x, FLAT, self.here.column_z],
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

    fn spline(&mut self, index: usize) -> Lanes {
        let program = self.program;
        let spline: &Spline = &program.splines[index];
        let flat = program.nodes[spline.coordinate as usize].flat;
        let stamp = if flat && spline.flat { self.here.column } else { self.here.batch };

        // Splines are used within others again and again.
        if self.here.splines_known[index] == stamp {
            return self.here.splines[index];
        }

        if let Some(chosen) = self.here.chosen.filter(|_| flat && spline.flat) {
            let result = self.for_columns(chosen, |world| world.spline(index));
            self.here.splines[index] = result;
            self.here.splines_known[index] = stamp;
            return result;
        }

        let at = self.get(spline.coordinate);
        let count = spline.count(&at);
        let mut part = spline.part(&count);
        let points = spline.locations.len();

        if spline.has_splines {
            for (values, end) in [(&mut part.from, 0), (&mut part.to, 1)] {
                // Places that are close to each other usually need the same one.
                let mut known = None;

                for lane in 0..LANES {
                    let count = count[lane] as usize;

                    if let SplineValue::Spline(inner) = spline.values[if end == 0 { count.saturating_sub(1) } else { count.min(points - 1) }] {
                        if known != Some(inner) {
                            self.spline(inner);
                            known = Some(inner);
                        }

                        values[lane] = self.here.splines[inner][lane];
                    }
                }
            }
        }

        let result = std::array::from_fn(|lane| {
            let (from, to, width) = (part.from[lane], part.to[lane], part.width[lane]);
            let away = at[lane] - part.start[lane];
            let t = away / width;
            let bend_from = part.slope_from[lane] * width - (to - from);
            let bend_to = -part.slope_to[lane] * width + (to - from);
            let between = lerp(t, from, to) + t * (1.0 - t) * lerp(t, bend_from, bend_to);
            // Straight on before the first point and after the last one.
            if count[lane] == 0 || count[lane] == points as i32 { from + part.slope_from[lane] * away } else { between }
        });
        self.here.splines[index] = result;
        self.here.splines_known[index] = stamp;
        result
    }
}

fn rarity(value: f32, wide: bool) -> f32 {
    let steps: &[(f32, f32)] = if wide { &[(-0.75, 0.5), (-0.5, 0.75), (0.5, 1.0), (0.75, 2.0)] } else { &[(-0.5, 0.75), (0.0, 1.0), (0.5, 1.5)] };
    steps.iter().find(|(limit, _)| value < *limit).map_or(if wide { 3.0 } else { 2.0 }, |step| step.1)
}
