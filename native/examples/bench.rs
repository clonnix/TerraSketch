//! How fast it looks at seeds: cargo run --release --example bench -- formulas.json

mod drawing;

use std::time::Instant;
use terrasketch::search::Scout;
use terrasketch::terrain::Generator;
use terrasketch::world::World;

fn main() {
    for path in std::env::args().skip(1) {
        let json = std::fs::read_to_string(&path).unwrap();
        let start = Instant::now();
        let generator = match Generator::new(&json) {
            Ok(generator) => generator,
            Err(error) => {
                println!("{path}: {error}");
                continue;
            }
        };
        let examples: serde_json::Value = serde_json::from_str(&json).unwrap();
        println!("{path}: ready after {} ms", start.elapsed().as_millis());
        let mut world = World::new(&generator.program);
        let start = Instant::now();
        let (mut right, mut close, mut worst) = (0, 0, 0);

        for example in examples["examples"].as_array().unwrap() {
            world.open(example[0].as_str().unwrap().parse().unwrap());
            let height = generator.height(&mut world, example[1].as_i64().unwrap() as i32, example[2].as_i64().unwrap() as i32);
            let real = example[9].as_i64().unwrap() as i32;
            right += i32::from(height == real);
            close += i32::from((height - real).abs() <= 2);
            worst = worst.max((height - real).abs());
        }

        println!("{path}: {right} of 256 heights are the same, {close} close, worst {worst}, {:.0} us each", start.elapsed().as_micros() as f64 / 256.0);
        for places in [1, 200] {
            let start = Instant::now();
            for seed in 0..50 {
                world.open(seed);
                (0..places).for_each(|i| { std::hint::black_box(generator.height(&mut world, i * 97, i * 31)); });
            }
            println!("  {places} places in a new seed: {:.0} us each", start.elapsed().as_micros() as f64 / 50.0 / f64::from(places));
        }
        println!("  estimates are {} blocks off, {} octaves", generator.error, generator.glimpse.octaves);

        for strict in [0, 1, 4] {
            let sketch = drawing::drawing(strict);
            let threads = std::thread::available_parallelism().unwrap().get();
            let start = Instant::now();
            let results: Vec<(u32, u32)> = std::thread::scope(|scope| {
                let workers: Vec<_> = (0..threads).map(|thread| {
                    let (generator, sketch) = (&generator, &sketch);
                    scope.spawn(move || {
                        let mut scout = Scout::new(generator, sketch);
                        let (mut seeds, mut found) = (0, 0);
                        while start.elapsed().as_secs_f64() < 2.0 {
                            for _ in 0..16 {
                                found += u32::from(scout.look(i64::from(seeds) * 7919 + (thread as i64) << 40, 0.75, false).is_some());
                                seeds += 1;
                            }
                        }
                        (seeds, found)
                    })
                }).collect();
                workers.into_iter().map(|worker| worker.join().unwrap()).collect()
            });
            let (seeds, found) = results.iter().fold((0, 0), |sum, result| (sum.0 + result.0, sum.1 + result.1));
            println!("  {strict} strict points: {:.0} seeds per second with {threads} threads, {found} of {seeds} are promising", f64::from(seeds) / start.elapsed().as_secs_f64());
        }
    }
}
