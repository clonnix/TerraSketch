//! What an estimate is made of, and how much of it is noise.
use terrasketch::program::{Spot, Step};
use terrasketch::terrain::Generator;
fn main() {
    for path in std::env::args().skip(1) {
        let generator = Generator::new(&std::fs::read_to_string(&path).unwrap()).unwrap();
        let program = &generator.glimpse;
        println!("== {path}: error {}, {} nodes, {} splines, {} octaves", generator.error, program.nodes.len(), program.splines.len(), program.octaves);
        let mut evaluations = 0;
        for node in &program.nodes {
            let (noise, what) = match &node.step {
                Step::Noise { noise, scale_xz, scale_y, shift, spot, .. } => (*noise, format!("noise xz {scale_xz} y {scale_y} shift {shift:?} column {}", *spot == Spot::Column)),
                Step::Shift { noise, order, .. } => (*noise, format!("shift {order:?}")),
                Step::Rarity { noise, .. } => (*noise, "rarity".into()),
                _ => continue,
            };
            evaluations += program.noises[noise].len();
            let layers: Vec<String> = program.noises[noise].layers().map(|(f, _, w)| format!("1/{:.0}:{w:.2}", 1.0 / f)).collect();
            println!("  noise {noise}: {what}, {}", layers.join(" ").len());
        }
        let start = std::time::Instant::now();
        let influences = generator.influences();
        println!("  measured in {} ms", start.elapsed().as_millis());
        for part in [0, 20, 40, 50, 60, 70, 75, 80, 85, 90, 95] {
            let (program, error) = generator.without(&influences, influences.len() * part / 100);
            let mut world = terrasketch::world::World::new(&program);
            let start = std::time::Instant::now();
            for seed in 0..400 { world.open(seed); for i in 0..125 { std::hint::black_box(generator.estimates(&mut world, &std::array::from_fn(|lane| lane as i32 * 200 + i * 7), &[i * 200; 8])); } }
            println!("  without {part}%: {} read, {} tables, {error} blocks off, {:.0} ns per height with 1000 per seed", program.octaves_per_place(), program.octaves, start.elapsed().as_nanos() as f64 / 400_000.0);
        }
        println!("  {evaluations} octaves are calculated for every height");
    }
}
