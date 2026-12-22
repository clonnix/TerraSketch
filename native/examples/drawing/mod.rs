use terrasketch::search::{Kind, Probe, RANGE, Sketch};

/// The drawing of the test: a mountain range with some strict points, and a river below it.
pub fn drawing(strict: usize) -> Sketch {
    let columns = 2 * RANGE + 16;
    let cell = |x: i32, z: i32| (z + RANGE) * columns + x + RANGE;
    let spots = |x: i32, z: i32, side: i32| [(x, z), (x, z - side), (x, z + side)].map(|(x, z)| (x * 208 - 1088, z * 208 - 1088));
    let probe = |kind, x, z, side, height, required, weight| Probe {
        kind, middle: cell(x, z), left: cell(x, z - side), right: cell(x, z + side), places: spots(x, z, side), height, height_off: 40, depth: 0.0, required, weight,
    };
    let mut probes: Vec<Probe> = [(5, 1, 203), (9, 1, 180), (1, 3, 150), (13, 3, 150)].into_iter().enumerate()
        .map(|(i, (x, z, height))| probe(Kind::Mountains, x, z, 0, height, i < strict, 0.075)).collect();

    for x in [2, 4, 6, 8, 10, 12] {
        probes.push(probe(Kind::Mountains, x, 2, 0, 175, false, 0.2 / 6.0));
        probes.push(probe(Kind::River, x, 8, 2, 56, false, 0.5 / 6.0));
    }

    Sketch { origin_x: -4000, origin_z: -4000, columns, rows: 2 * RANGE + 12, step: 208, probes }
}

/// Five long lines with many points, like a drawing of a whole island.
#[allow(dead_code)]
pub fn large() -> Sketch {
    let mut sketch = drawing(0);
    sketch.probes.clear();
    let cell = |x: i32, z: i32| (z + RANGE) * sketch.columns + x + RANGE;
    let place = |x: i32, z: i32| (sketch.origin_x + (x + RANGE) * sketch.step, sketch.origin_z + (z + RANGE) * sketch.step);

    for line in 0..5 {
        for i in 0..18 {
            let (x, z) = (1 + i * 13 / 17, 1 + (line * 2 + i * (line - 2) / 9).clamp(0, 8));
            let river = line == 2;
            let height = if river { 56 } else { 180 };
            sketch.probes.push(Probe {
                kind: if river { Kind::River } else { Kind::Mountains }, middle: cell(x, z), left: cell(x, z - 1), right: cell(x, z + 1),
                places: [place(x, z), place(x, z - 1), place(x, z + 1)], height, height_off: 55, depth: 0.0, required: false, weight: 1.0 / 90.0,
            });
        }
    }

    sketch
}
