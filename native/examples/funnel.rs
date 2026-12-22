//! Which first look finds the best seeds in the same time: funnel formulas.json seconds [large]
mod drawing;
use std::time::Instant;
use terrasketch::random::nth_seed;
use terrasketch::search::{RANGE, Scout, Sketch};
use terrasketch::terrain::Generator;

/// Moves every probe to the closest cell of a grid with twice the distance.
fn coarser(sketch: &Sketch) -> Sketch {
    let mut sketch = sketch.clone();
    let columns = sketch.columns;
    for probe in &mut sketch.probes {
        for cell in [&mut probe.middle, &mut probe.left, &mut probe.right] {
            let (x, z) = (*cell % columns, *cell / columns);
            *cell = (z & !1).max(RANGE) * columns + (x & !1).max(RANGE);
        }
    }
    sketch
}

/// Only some of the probes, spread over the drawing.
fn fewer(sketch: &Sketch, every: usize) -> Sketch {
    let mut sketch = sketch.clone();
    sketch.probes = sketch.probes.iter().enumerate().filter(|(i, _)| i % every == 0).map(|(_, probe)| probe.clone()).collect();
    let all: f32 = sketch.probes.iter().map(|probe| probe.weight).sum();
    sketch.probes.iter_mut().for_each(|probe| probe.weight /= all);
    sketch
}

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    let generator = Generator::new(&std::fs::read_to_string(&arguments[1]).unwrap()).unwrap();
    let seconds: f64 = arguments[2].parse().unwrap();
    let whole = if arguments.len() > 3 { drawing::large() } else { drawing::drawing(0) };
    let mut judge = Scout::new(&generator, &whole);

    for (name, sketch) in [("as it is", whole.clone()), ("coarser", coarser(&whole)), ("a third", fewer(&whole, 3)), ("a third, coarser", coarser(&fewer(&whole, 3))), ("a sixth, coarser", coarser(&fewer(&whole, 6)))] {
        let mut scout = Scout::new(&generator, &sketch);
        let (mut found, mut needed, mut count, start) = (Vec::new(), 0.3f32, 0, Instant::now());
        while start.elapsed().as_secs_f64() < seconds {
            for i in 0..16 {
                if let Some(best) = scout.rough(nth_seed(9, count + i), needed) { found.push(best); }
            }
            count += 16;
            // One in a hundred gets further.
            if found.len() > 40 && count % 256 == 0 {
                found.sort_by(|a, b| b.score.total_cmp(&a.score));
                let keep = (count as usize / 100).max(20).min(found.len());
                needed = needed.max(found[keep - 1].score - 1e-4);
                found.truncate(keep);
            }
        }
        found.sort_by(|a, b| b.score.total_cmp(&a.score));
        found.truncate((count as usize / 100).max(20));
        let mut real: Vec<f32> = found.iter().map(|best| judge.settle_from(best.seed, best.move_x, best.move_z).score).collect();
        real.sort_by(|a, b| b.total_cmp(a));
        println!("{name:18} {:6.0} seeds/s, best {:.3}, average of the best ten {:.3}", f64::from(count) / seconds, real[0], real.iter().take(10).sum::<f32>() / 10.0);
    }
}
