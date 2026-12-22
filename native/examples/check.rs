//! Compares with numbers that the game calculated: cargo run --release --example check -- formulas.json

use std::time::Instant;
use terrasketch::program::{Compiler, Id, Spot};
use terrasketch::world::World;

fn main() {
    for path in std::env::args().skip(1) {
        let json: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).unwrap()).unwrap();
        let mut compiler = Compiler::new(&json).unwrap();
        let mut roots: Vec<(&str, usize, Id)> = Vec::new();
        println!("== {path}");

        for (name, column) in [("depth", 3), ("temperature", 4), ("vegetation", 5), ("continents", 6), ("erosion", 7), ("ridges", 8), ("final_density", 10)] {
            match compiler.compile(&json["roots"][name], Spot::Here) {
                Ok(id) => roots.push((name, column, id)),
                Err(error) => println!("{name}: {error}"),
            }
        }

        let program = compiler.finish();
        println!("{} steps, {} splines, {} noises, {} octaves", program.nodes.len(), program.splines.len(), program.noises.len(), program.octaves);
        let mut world = World::new(&program);
        let sea = json["sea_level"].as_i64().unwrap() as i32;
        let mut worst = vec![(0f64, 0); roots.len()];
        let examples = json["examples"].as_array().unwrap();

        for example in examples {
            let number = |i: usize| example[i].as_f64().unwrap();
            world.open(example[0].as_str().unwrap().parse().unwrap());
            let (x, z) = (number(1) as i32, number(2) as i32);
            world.go_to(&[x; 8], sea, &[z; 8]);

            for (root, worst) in roots.iter().zip(&mut worst) {
                let differences: Vec<f64> = if root.0 == "final_density" {
                    let heights: [i32; 8] = std::array::from_fn(|i| number(10 + (i % 6) * 2) as i32);
                    world.climb_to(&heights);
                    let values = world.get(root.2);
                    (0..6).map(|i| (f64::from(values[i]) - number(11 + i * 2)).abs()).collect()
                } else {
                    vec![(f64::from(world.get(root.2)[0]) - number(root.1)).abs()]
                };

                for difference in differences {
                    worst.0 = worst.0.max(difference);
                    worst.1 += usize::from(difference > 1.0e-3);
                }
            }
        }

        for (root, worst) in roots.iter().zip(&worst) {
            println!("{:14} largest difference {:.7}, {} are wrong, the same for a column: {}", root.0, worst.0, worst.1, program.nodes[root.2 as usize].flat);
        }

        for (name, _, id) in roots.iter().filter(|root| root.0 == "depth" || root.0 == "final_density") {
            let (mut count, start) = (0u32, Instant::now());

            while start.elapsed().as_secs_f64() < 1.0 {
                world.open(i64::from(count));

                for i in 0..32 {
                    world.go_to(&std::array::from_fn(|lane| lane as i32 * 200 + i * 7), sea, &[i * 200; 8]);
                    std::hint::black_box(world.get(*id));
                }

                count += 1;
            }

            println!("{name}: {:.0} ns per place, new seeds included", start.elapsed().as_nanos() as f64 / f64::from(count) / 256.0);
        }
    }
}
