//! Which part of the formulas tells the most about the height of the ground.
use terrasketch::noise::LANES;
use terrasketch::program::{Compiler, Spot};
use terrasketch::terrain::Generator;
use terrasketch::world::World;

fn main() {
    for path in std::env::args().skip(1) {
        let json = std::fs::read_to_string(&path).unwrap();
        let Ok(generator) = Generator::new(&json) else { println!("{path}: no"); continue };
        let export: serde_json::Value = serde_json::from_str(&json).unwrap();
        println!("{path}: now {} blocks off with {} octaves", generator.error, generator.glimpse.octaves);
        let mut real = Vec::new();
        let mut world = World::new(&generator.program);
        for seed in 0..32i64 {
            world.open(seed * 77 + 5);
            for i in 0..64i32 { real.push(generator.height(&mut world, i * 709, i * 263 % 64 * 811)); }
        }
        for simplify in [Some(0.1f32), None] {
            let mut compiler = Compiler::new(&export).unwrap();
            if let Some(s) = simplify { compiler = compiler.simplified(s); }
            let depth = compiler.compile(&export["roots"]["depth"], Spot::Here).unwrap();
            let last = compiler.compile(&export["roots"]["final_density"], Spot::Here).unwrap();
            let program = compiler.finish();
            let mut world = World::new(&program);
            let mut values = vec![Vec::with_capacity(real.len()); program.nodes.len()];
            for seed in 0..32i64 {
                world.open(seed * 77 + 5);
                for i in (0..64i32).step_by(LANES) {
                    world.go_to(&std::array::from_fn(|l| (i + l as i32) * 709), generator.sea_level, &std::array::from_fn(|l| (i + l as i32) * 263 % 64 * 811));
                    for (id, list) in values.iter_mut().enumerate() { list.extend(world.get(id as u32)); }
                }
            }
            let mut found: Vec<(i32, i32, usize, usize, bool)> = values.iter().enumerate().map(|(id, list)| {
                let mut order: Vec<usize> = (0..list.len()).collect();
                order.sort_by(|&a, &b| list[a].total_cmp(&list[b]));
                let steps: Vec<(f32, f32)> = order.chunks(32).map(|g| { let mut h: Vec<i32> = g.iter().map(|&i| real[i]).collect(); h.sort_unstable();
                    (g.iter().map(|&i| list[i]).sum::<f32>() / g.len() as f32, h[h.len() / 2] as f32) }).collect();
                let mut errors: Vec<i32> = order.iter().map(|&i| {
                    let after = steps.partition_point(|s| s.0 <= list[i]);
                    let h = if after == 0 || after == steps.len() { steps[after.saturating_sub(1)].1 } else { let (f, t) = (steps[after - 1], steps[after]); f.1 + (t.1 - f.1) * (list[i] - f.0) / (t.0 - f.0) };
                    (h as i32 - real[i]).abs()
                }).collect();
                errors.sort_unstable();
                let octaves = program.trimmed(id as u32, &vec![u32::MAX; program.nodes.len()]).octaves;
                (errors[errors.len() * 3 / 4], errors[errors.len() * 9 / 10], octaves, id, program.nodes[id].flat)
            }).collect();
            println!("  {} depth is {:?}, last is {:?}", if simplify.is_some() { "simple" } else { "whole " }, found[depth as usize], found[last as usize]);
            found.sort();
            for f in found.iter().take(5) { println!("    {f:?} {:.90}", format!("{:?}", program.nodes[f.3].step)); }
            let mut cheap = found.clone(); cheap.retain(|f| f.4); 
            for f in cheap.iter().take(3) { println!("    flat {f:?}"); }
        }
    }
}
