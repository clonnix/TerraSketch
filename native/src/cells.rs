//! Noise of the Lithostitched library: every cell of a grid has a point at a random place, and the closest ones count.

use crate::program::{Id, Spot};
use crate::random::JavaRandom;

pub const X_STEP: i64 = 341_873_128_712;
pub const Y_STEP: i64 = 297_845_856_431;
pub const Z_STEP: i64 = 132_897_987_541;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Metric {
    Straight,
    Squared,
    Manhattan,
    Chebyshev,
}

/// What the result is made of. The numbers after the first two are for programs of the graphics card.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Wanted {
    Value,
    First,
    Second,
    Sum,
    Difference,
    Product,
    Quotient,
}

#[derive(Clone, PartialEq, Debug)]
pub struct CellShape {
    pub width: i32,
    /// Zero for cells that are the same at every height.
    pub height: i32,
    pub jitter: f32,
    pub metric: Metric,
    pub salt: i32,
    pub spot: Spot,
    /// Points where this formula is not between the two numbers do not count.
    pub condition: Option<(Id, f32, f32)>,
}

/// The two closest points, and the random number of the closest one.
#[derive(Clone, Copy, Default, Debug)]
pub struct Nearest {
    pub first: f32,
    pub second: f32,
    pub value: f32,
    pub first_point: [i32; 3],
    pub second_point: [i32; 3],
}

impl Metric {
    fn of(self, x: i32, y: i32, z: i32) -> f32 {
        let (x, y, z) = (x as f32, y as f32, z as f32);
        match self {
            Self::Straight => (x * x + y * y + z * z).sqrt(),
            Self::Squared => x * x + y * y + z * z,
            Self::Manhattan => x.abs() + y.abs() + z.abs(),
            Self::Chebyshev => x.abs().max(y.abs()).max(z.abs()),
        }
    }
}

impl Wanted {
    pub fn of(self, nearest: &Nearest) -> f32 {
        let (first, second) = (nearest.first, nearest.second);
        match self {
            Self::Value => nearest.value,
            Self::First => first,
            Self::Second => second,
            Self::Sum => (second + first) * 0.5,
            Self::Difference => second - first,
            Self::Product => second * first * 0.5,
            Self::Quotient => first / second,
        }
    }

    pub fn needs_first(self) -> bool {
        !matches!(self, Self::Value | Self::Second)
    }

    pub fn needs_second(self) -> bool {
        !matches!(self, Self::Value | Self::First)
    }
}

impl CellShape {
    /// How far a point can be from the corner of its cell.
    pub fn reach(&self, size: i32) -> i32 {
        (size as f32 * self.jitter) as i32
    }

    pub fn nearest(&self, seed: i64, x: i32, y: i32, z: i32) -> Nearest {
        let flat = self.height == 0;
        let (cell_x, cell_z) = (x.div_euclid(self.width), z.div_euclid(self.width));
        let heights = if flat { 0..=0 } else { let cell = y.div_euclid(self.height); cell - 1..=cell + 1 };
        let mut nearest = Nearest { first: f32::MAX, second: f32::MAX, value: f32::MAX, ..Nearest::default() };

        for cx in cell_x - 1..=cell_x + 1 {
            for cy in heights.clone() {
                for cz in cell_z - 1..=cell_z + 1 {
                    let own = i64::from(cx).wrapping_mul(X_STEP).wrapping_add(i64::from(cy).wrapping_mul(Y_STEP)).wrapping_add(i64::from(cz).wrapping_mul(Z_STEP));
                    let mut random = JavaRandom::new(own.wrapping_add(seed).wrapping_add(i64::from(self.salt)));
                    let mut point = |cell: i32, size: i32| cell * size + random.next_below(self.reach(size) + 1);
                    let point_x = point(cx, self.width);
                    let point_y = if flat { 0 } else { point(cy, self.height) };
                    let point_z = point(cz, self.width);
                    let value = random.next_f32();
                    let distance = self.metric.of(point_x - x, if flat { 0 } else { point_y - y }, point_z - z);

                    if distance < nearest.first {
                        (nearest.second, nearest.second_point) = (nearest.first, nearest.first_point);
                        (nearest.first, nearest.first_point, nearest.value) = (distance, [point_x, point_y, point_z], value);
                    } else if distance < nearest.second {
                        (nearest.second, nearest.second_point) = (distance, [point_x, point_y, point_z]);
                    }
                }
            }
        }

        nearest
    }
}
