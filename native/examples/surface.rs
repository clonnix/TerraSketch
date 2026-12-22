//! How much faster heights are without what only matters below the ground, and how often they are wrong.
use std::time::Instant;
use terrasketch::terrain::Generator;
use terrasketch::world::World;
fn main() { for path in std::env::args().skip(1) {
    let json = std::fs::read_to_string(&path).unwrap();
    let t = Instant::now(); let g = Generator::new(&json).unwrap(); let ready = t.elapsed().as_millis();
    if g.surface.nodes.is_empty() { println!("{path}: nothing to leave out, ready in {ready} ms"); continue; }
    let (mut a, mut b) = (World::new(&g.program), World::new(&g.surface));
    let (mut ta, mut tb, mut two, mut ten, mut n) = (0.0, 0.0, 0, 0, 0);
    for s in 0..60 { a.open(s * 7 + 5000); b.open(s * 7 + 5000);
        let at = |i: i32| (i * 97 % 3001, i * 331 % 2999);
        let t = Instant::now(); let x: Vec<i32> = (0..90).map(|i| g.height(&mut a, at(i).0, at(i).1)).collect(); ta += t.elapsed().as_secs_f64();
        let t = Instant::now(); let y: Vec<i32> = (0..90).map(|i| g.height(&mut b, at(i).0, at(i).1)).collect(); tb += t.elapsed().as_secs_f64();
        for (x, y) in x.iter().zip(&y) { n += 1; two += i32::from((x - y).abs() > 2); ten += i32::from((x - y).abs() > 10); } }
    println!("{path}: ready in {ready} ms, tables {} -> {}, {:.1} -> {:.1} us per height, {:.2}x; {:.1}% more than 2 blocks off, {:.1}% more than 10", g.program.octaves, g.surface.octaves, ta * 1e6 / n as f64, tb * 1e6 / n as f64, ta / tb, two as f64 * 100. / n as f64, ten as f64 * 100. / n as f64);
} }
