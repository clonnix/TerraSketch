//! Writes everything that a graphics card needs into a folder, or compares what it found with the processor:
//! gpu formulas.json folder write, or gpu formulas.json folder compare. DRAWING can be a file with another drawing.

mod drawing;

use std::path::Path;
use terrasketch::random::{Positions, nth_seed};
use terrasketch::search::{EXACT_CELLS, EXACT_STEP, FINE_CELLS, FINE_STEP, SIEVE_CELLS, SIEVE_STEP, Scout};
use terrasketch::terrain::Generator;

/// How many seeds are written, unless SEEDS says something else.
const SEEDS: i32 = 4096;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    let generator = Generator::new(&std::fs::read_to_string(&arguments[1]).unwrap()).unwrap();
    let folder = Path::new(&arguments[2]);
    let sketch = if let Ok(path) = std::env::var("DRAWING") { drawing::read(&path) } else if arguments.len() > 4 { drawing::large() } else { drawing::drawing(1) };

    if arguments[3] == "write" {
        let shaders = terrasketch::gpu::write(&generator, &sketch).unwrap_or_else(|error| panic!("{error}"));
        std::fs::write(folder.join("shuffle.glsl"), &shaders.shuffle).unwrap();
        std::fs::write(folder.join("look.glsl"), &shaders.look).unwrap();
        let bytes = |words: &[u32]| words.iter().flat_map(|word| word.to_le_bytes()).collect::<Vec<u8>>();
        let count = std::env::var("SEEDS").map_or(SEEDS, |text| text.parse().unwrap());
        let seeds: Vec<u32> = (0..count).flat_map(|i| Positions::of_seed(nth_seed(7, i)).words())
            .chain((0..count).flat_map(|i| [nth_seed(7, i) as u32, (nth_seed(7, i) as u64 >> 32) as u32])).collect();
        std::fs::write(folder.join("seeds.bin"), bytes(&seeds)).unwrap();
        std::fs::write(folder.join("names.bin"), bytes(&shaders.names)).unwrap();
        std::fs::write(folder.join("numbers.bin"), bytes(&shaders.numbers.iter().map(|number| number.to_bits()).collect::<Vec<_>>())).unwrap();
        std::fs::write(folder.join("layout.txt"), format!("{} {} {} {} {} {}", shaders.octaves, sketch.origin_x, sketch.origin_z, sketch.columns, sketch.step, shaders.words)).unwrap();
        std::fs::write(folder.join("probes.bin"), bytes(&sketch.words())).unwrap();

        for (name, sieve, lattice) in [("sieve", &shaders.sieve, sketch.lattice(SIEVE_STEP, SIEVE_CELLS)), ("fine", &shaders.fine, sketch.lattice(FINE_STEP, FINE_CELLS)), ("exact", &shaders.exact, sketch.lattice(EXACT_STEP, EXACT_CELLS))] {
            let (Some(sieve), Some(lattice)) = (sieve, lattice) else { continue };
            let path = |part: &str| folder.join(format!("{name}{part}"));
            std::fs::write(path("-shuffle.glsl"), &sieve.shuffle).unwrap();
            std::fs::write(path(".glsl"), &sieve.sift).unwrap();
            std::fs::write(path("-names.bin"), bytes(&sieve.names)).unwrap();
            std::fs::write(path("-numbers.bin"), bytes(&sieve.numbers.iter().map(|number| number.to_bits()).collect::<Vec<_>>())).unwrap();
            // Which kind of picture it is and its size, and then the numbers of all of them.
            let shapes: Vec<String> = sieve.tables.iter().map(|table| format!("{:?} {} {} {}", table.kind, table.size[0], table.size[1], table.size[2])).collect();
            std::fs::write(path("-tables.txt"), shapes.join("\n")).unwrap();
            std::fs::write(path("-tables.bin"), bytes(&sieve.tables.iter().flat_map(|table| &table.numbers).map(|number| number.to_bits()).collect::<Vec<_>>())).unwrap();
            let layout = [sieve.octaves as i32, sieve.words as i32, lattice.columns, lattice.rows, lattice.origin_x, lattice.origin_z, lattice.step, lattice.probes.len() as i32];
            std::fs::write(path("-layout.txt"), layout.map(|number| number.to_string()).join(" ")).unwrap();
            println!("{name}: {} octaves, {} words, {} by {} cells, {} probes", sieve.octaves, sieve.words, lattice.columns, lattice.rows, lattice.probes.len());
        }

        println!("{} numbers, {} octaves, {} words, {} probes, {} letters", shaders.numbers.len(), shaders.octaves, shaders.words, sketch.probes.len(), shaders.look.len());
        return;
    }

    let results = std::fs::read(folder.join("results.bin")).unwrap();
    let mut scout = Scout::new(&generator, &sketch);
    let mut worst = 0f32;
    let mut wrong = 0;
    let mut count = 0;

    for result in results.chunks_exact(16) {
        let number = |i: usize| i32::from_le_bytes(result[i * 4..i * 4 + 4].try_into().unwrap());
        let move_of = |number: i32| number * 2 - terrasketch::search::RANGE;
        let (x, z) = (move_of(number(1) % 15), move_of(number(1) / 15));
        let difference = (scout.score_on_grid(nth_seed(7, number(0)), x, z) - number(2) as f32 / 1_048_575.0).abs();
        worst = worst.max(difference);
        wrong += i32::from(difference > 0.1);
        count += 1;
    }

    let found = (0..SEEDS).filter(|&i| scout.look(nth_seed(7, i), std::env::var("NEEDED").map_or(0.6, |text| text.parse().unwrap()), false).is_some()).count();
    println!("{count} results, the largest difference is {worst}, {wrong} are wrong. The processor found {found}");
}
