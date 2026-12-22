//! Runs a program for the world of one seed.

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
            Step::Sine(a) => self.get(a).map(f32::sin),
            Step::Cosine(a) => self.get(a).map(f32::cos),
            Step::Floor(a) => self.get(a).map(f32::floor),
            Step::Ceiling(a) => self.get(a).map(f32::ceil),
            Step::Coordinate(axis) => [self.x, self.y, self.z][axis as usize].map(|value| value as f32),
            Step::Gradient { from_y, to_y, from, to } => self.y.map(|y| (from + ((y - from_y) / (to_y - from_y)).clamp(0.0, 1.0) * (to - from)) as f32),
            Step::Noise { noise, scale_xz, scale_y, shift, spot } => {
                let shifts = shift.map(|id| id.map(|id| self.get(id)));
                let mut place = self.place(spot);

                for (axis, scale) in [scale_xz, scale_y, scale_xz].into_iter().enumerate() {
                    for lane in 0..LANES {
                        place[axis][lane] = place[axis][lane] * scale + shifts[axis].map_or(0.0, |shift| f64::from(shift[lane]));
                    }
                }

                self.noise(noise, &place)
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
        }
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
    fn noise(&mut self, index: usize, place: &[Places; 3]) -> Lanes {
        let shape = &self.program.noises[index];
        let start = self.program.spaces[index];
        let space = start..start + shape.len();

        if self.shuffled[index] != self.turn {
            self.shuffled[index] = self.turn;
            shape.shuffle(&self.positions, &mut self.octaves[space.clone()]);
        }

        shape.at(&self.octaves[space], &place[0], &place[1], &place[2])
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
