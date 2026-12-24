//! Turns a drawing into a few numbers for each place of a lattice.
//!
//! What a place adds to the score only depends on how high it is there. Many probes are close to each other or ask for about
//! the same height, so these curves are nearly the same ones again and again. A few basic curves are enough for all of them.

use crate::search::Lattice;

/// How many basic curves there are, because pictures have four numbers at every point.
pub const CURVES: usize = 4;
/// How many heights a curve has.
const POINTS: usize = 192;
/// How often the search for the basic curves is repeated.
const TURNS: usize = 60;
/// Heights that nearly never happen still count this much, compared to an average one.
const RARE: f32 = 0.2;

pub struct Kernel {
    /// The heights of the first and the last point, and what all curves are at every point.
    pub from: f32,
    pub to: f32,
    pub curves: Vec<[f32; CURVES]>,
    /// For every group of moves: the places that matter, and how much of each curve they add.
    pub groups: Vec<Vec<([i32; 2], [f32; CURVES])>>,
}

impl Kernel {
    /// The curves at one height.
    pub fn at(&self, height: f32) -> [f32; CURVES] {
        let at = ((height - self.from) / (self.to - self.from)).clamp(0.0, 1.0) * (POINTS - 1) as f32;
        let point = (at as usize).min(POINTS - 2);
        let part = at - point as f32;
        std::array::from_fn(|i| self.curves[point][i] * (1.0 - part) + self.curves[point + 1][i] * part)
    }

    /// `usual` has heights that are as common as they are in the world, and every group of moves is so far away from a place
    /// of the lattice.
    pub fn new(lattice: &Lattice, usual: &[f32], sea: f32, groups: &[f32]) -> Self {
        let (from, to) = usual.iter().fold((f32::INFINITY, f32::NEG_INFINITY), |(from, to), &height| (from.min(height), to.max(height)));
        let to = to.max(from + 1.0);
        let height = |point: usize| from + point as f32 / (POINTS - 1) as f32 * (to - from);
        let mut places: Vec<(usize, [i32; 2], Vec<f32>)> = Vec::new();

        for (group, more) in groups.iter().enumerate() {
            for probe in &lattice.probes {
                let at = [0, 1].map(|axis| probe.part[axis] + more);
                let rates: Vec<f32> = (0..POINTS).map(|point| probe.rate(height(point), sea) * probe.weight).collect();

                for (east, south) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                    let share = |axis: usize, far: i32| if far == 1 { at[axis].fract() } else { 1.0 - at[axis].fract() };
                    let weight = share(0, east) * share(1, south);
                    let place = [probe.cell[0] + at[0] as i32 + east, probe.cell[1] + at[1] as i32 + south];

                    if weight <= 0.0 {
                        continue;
                    }

                    let found = places.iter().position(|other| other.0 == group && other.1 == place).unwrap_or_else(|| {
                        places.push((group, place, vec![0.0; POINTS]));
                        places.len() - 1
                    });
                    places[found].2.iter_mut().zip(&rates).for_each(|(sum, rate)| *sum += rate * weight);
                }
            }
        }

        // How common the height of every point is, a bit smoother than the examples.
        let mut common = vec![0.0f32; POINTS];

        for &one in usual {
            let at = (one - from) / (to - from) * (POINTS - 1) as f32;
            common.iter_mut().enumerate().for_each(|(point, sum)| *sum += (1.0 - (point as f32 - at).abs() / 6.0).max(0.0));
        }

        let average = common.iter().sum::<f32>() / POINTS as f32;
        common.iter_mut().for_each(|common| *common = (*common / average + RARE).sqrt());
        // The basic curves are those that explain the most of all others, one after another.
        let mut left: Vec<Vec<f32>> = places.iter().map(|place| place.2.iter().zip(&common).map(|(rate, common)| rate * common).collect()).collect();
        let mut curves = vec![[0.0; CURVES]; POINTS];
        let mut shares = vec![[0.0; CURVES]; places.len()];

        for curve in 0..CURVES {
            let Some(start) = left.iter().max_by(|a, b| length(a).total_cmp(&length(b))) else { break };
            let mut best = start.clone();

            if length(&best) < 1e-6 {
                break;
            }

            for _ in 0..TURNS {
                let mut next = vec![0.0f32; POINTS];

                for one in &left {
                    let share = one.iter().zip(&best).map(|(a, b)| a * b).sum::<f32>();
                    next.iter_mut().zip(one).for_each(|(sum, value)| *sum += value * share);
                }

                let size = length(&next).max(1e-20);
                best = next.into_iter().map(|value| value / size).collect();
            }

            // Pictures are the most exact for numbers around one.
            let largest = best.iter().zip(&common).map(|(value, common)| (value / common).abs()).fold(1e-20, f32::max);

            for (one, shares) in left.iter_mut().zip(&mut shares) {
                let share = one.iter().zip(&best).map(|(a, b)| a * b).sum::<f32>();
                one.iter_mut().zip(&best).for_each(|(value, best)| *value -= best * share);
                shares[curve] = share * largest;
            }

            curves.iter_mut().enumerate().for_each(|(point, curves)| curves[curve] = best[point] / common[point] / largest);
        }

        if std::env::var("TABLES").is_ok() {
            let all: f32 = places.iter().map(|place| place.2.iter().zip(&common).map(|(rate, common)| (rate * common).powi(2)).sum::<f32>()).sum();
            eprintln!("{} places, {:.2} % of the curves is lost", places.len(), left.iter().map(|one| length(one).powi(2)).sum::<f32>() / all * 100.0);
        }

        let groups = (0..groups.len()).map(|group| places.iter().zip(&shares).filter(|(place, _)| place.0 == group).map(|(place, shares)| (place.1, *shares)).collect()).collect();
        Self { from, to, curves, groups }
    }
}

fn length(values: &[f32]) -> f32 {
    values.iter().map(|value| value * value).sum::<f32>().sqrt()
}
