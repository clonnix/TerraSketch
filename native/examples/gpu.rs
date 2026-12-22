//! Writes everything that a graphics card needs into a folder, or compares what it found with the processor:
//! gpu formulas.json folder write, or gpu formulas.json folder compare

mod drawing;

use std::path::Path;
use terrasketch::random::{Positions, nth_seed};
use terrasketch::search::Scout;
use terrasketch::terrain::Generator;

const SEEDS: i32 = 4096;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    let generator = Generator::new(&std::fs::read_to_string(&arguments[1]).unwrap()).unwrap();
    let folder = Path::new(&arguments[2]);
    let sketch = drawing::drawing(1);

    if arguments[3] == "write" {
        let shaders = terrasketch::gpu::write(&generator).unwrap_or_else(|error| panic!("{error}"));
        std::fs::write(folder.join("shuffle.glsl"), &shaders.shuffle).unwrap();
        std::fs::write(folder.join("look.glsl"), &shaders.look).unwrap();
        let bytes = |words: &[u32]| words.iter().flat_map(|word| word.to_le_bytes()).collect::<Vec<u8>>();
        let seeds: Vec<u32> = (0..SEEDS).flat_map(|i| Positions::of_seed(nth_seed(7, i)).words()).collect();
        std::fs::write(folder.join("seeds.bin"), bytes(&seeds)).unwrap();
        std::fs::write(folder.join("probes.bin"), bytes(&sketch.words())).unwrap();
        println!("{} octaves, {} probes, {} letters", shaders.octaves, sketch.probes.len(), shaders.look.len());
        return;
    }

    let results = std::fs::read(folder.join("results.bin")).unwrap();
    let mut scout = Scout::new(&generator, &sketch);
    let mut worst = 0f32;
    let mut wrong = 0;
    let mut count = 0;

    for result in results.chunks_exact(16) {
        let number = |i: usize| i32::from_le_bytes(result[i * 4..i * 4 + 4].try_into().unwrap());
        let move_of = |number: i32| (number * 2 - terrasketch::search::RANGE) * sketch.step;
        let (x, z) = (move_of(number(1) % 15), move_of(number(1) / 15));
        let difference = (scout.score_at(nth_seed(7, number(0)), x, z) - number(2) as f32 / 1_048_575.0).abs();
        worst = worst.max(difference);
        wrong += i32::from(difference > 0.01);
        count += 1;
    }

    let found = (0..SEEDS).filter(|&i| scout.look(nth_seed(7, i), 0.6, false).is_some()).count();
    println!("{count} results, the largest difference is {worst}, {wrong} are wrong. The processor found {found}");
}
