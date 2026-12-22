//! Whether an even rougher look sorts out seeds without losing the best ones: rougher formulas.json seeds
#[allow(dead_code)]
mod drawing;

use terrasketch::search::{RANGE, Scout, Sketch};
use terrasketch::terrain::Generator;

/// Fewer probes, all of them on every second cell.
fn thinned(sketch: &Sketch, every: usize, snap: bool) -> Sketch {
    let mut thin = sketch.clone();
    let mut kept: Vec<_> = sketch.probes.iter().enumerate().filter(|(i, _)| i % every == every / 2).map(|(_, probe)| probe.clone()).collect();
    let all: f32 = kept.iter().map(|probe| probe.weight).sum();
    let columns = sketch.columns;
    let away = |by: i32| by.signum() * ((by.abs() + 1) & !1);
    for probe in &mut kept {
        probe.weight /= all;
        if snap {
            let at = |cell: i32| (cell % columns, cell / columns);
            let (x, z) = at(probe.middle);
            let middle = (x & !1, z & !1);
            let side = |cell: i32| {
                let to = at(cell);
                let (x2, z2) = (middle.0 + away(to.0 - x), middle.1 + away(to.1 - z));
                let clamp = |v: i32, size: i32| if v < RANGE { RANGE } else if v >= size - RANGE { v - 2 } else { v };
                clamp(z2, sketch.rows) * columns + clamp(x2, columns)
            };
            (probe.left, probe.right) = (side(probe.left), side(probe.right));
            probe.middle = middle.1 * columns + middle.0;
        }
    }
    thin.probes = kept;
    thin
}

fn scores(generator: &Generator, sketch: &Sketch, seeds: i64, needed: f32) -> (Vec<f32>, f64) {
    let halves: Vec<(Vec<f32>, usize)> = std::thread::scope(|scope| {
        let parts: Vec<_> = (0..2).map(|half| scope.spawn(move || {
            let mut scout = Scout::new(generator, sketch);
            let mut asked = 0;
            let found = (seeds / 2 * half..seeds / 2 * (half + 1)).map(|seed| { let s = scout.rough(seed * 7919 + 13, needed).map_or(0.0, |found| found.score); asked += scout.asked(); s }).collect();
            (found, asked)
        })).collect();
        parts.into_iter().map(|part| part.join().unwrap()).collect()
    });
    let asked = halves.iter().map(|half| half.1).sum::<usize>() as f64 / seeds as f64;
    (halves.into_iter().flat_map(|half| half.0).collect(), asked)
}

fn sorted(values: &[f32]) -> Vec<f32> { let mut v = values.to_vec(); v.sort_by(|a, b| b.total_cmp(a)); v }

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    let json = std::fs::read_to_string(&arguments[1]).unwrap();
    let seeds: i64 = arguments[2].parse().unwrap();
    let generator = Generator::new(&json).unwrap();
    let mut hard = drawing::large();
    let extra: i32 = arguments[3].parse().unwrap();
    hard.probes.iter_mut().for_each(|probe| { probe.height_off = 35; if probe.height > 100 { probe.height += extra } });

    for (name, sketch) in [("small", drawing::drawing(1)), ("large", drawing::large()), ("hard", hard)] {
        let (whole, everything) = scores(&generator, &sketch, seeds, -1.0);
        let order = sorted(&whole);
        // About where the list of finds is after a few minutes.
        let needed = order[whole.len() / 1000];
        let (_, now) = scores(&generator, &sketch, seeds, needed);
        println!("== {name}: {everything:.0} heights for a whole look, {now:.0} when it stops below {needed:.3}");
        for count in [100usize, 1000, 10_000].into_iter().filter(|&count| count <= whole.len()) {
            let bests: Vec<f32> = whole.chunks_exact(count).map(|part| part.iter().copied().fold(0.0, f32::max)).collect();
            println!("  the best of {count} seeds: {:.3}", bests.iter().sum::<f32>() / bests.len() as f32);
        }
        let best = order[19];
        for (every, snap) in [(1, true), (2, true), (3, true), (4, true), (6, true), (9, true), (6, false)] {
            if sketch.probes.len() / every < 5 { continue; }
            let thin = thinned(&sketch, every, snap);
            assert!(thin.is_valid());
            let (guess, _) = scores(&generator, &thin, seeds, -1.0);
            let ranks = sorted(&guess);
            print!("  {} probes, {}:", thin.probes.len(), if snap { "coarse grid" } else { "same grid" });
            for share in [100, 33, 10] {
                let limit = ranks[guess.len() / share];
                let kept = whole.iter().zip(&guess).filter(|(whole, guess)| **whole >= best && **guess >= limit).count();
                let of = whole.iter().filter(|&&score| score >= best).count();
                let passed = guess.iter().filter(|&&score| score >= limit).count() as f64 / guess.len() as f64;
                let (_, first) = scores(&generator, &thin, seeds, limit - 1e-4);
                let total = first + passed * now;
                print!("  {:.0}% go on: keeps {kept}/{of}, {total:.0} heights ({:.1}x less)", passed * 100.0, now / total);
            }
            println!();
        }
    }
}
