use terrasketch::noise::LANES;
use terrasketch::program::{Compiler, Spot};
use terrasketch::terrain::Generator;
use terrasketch::world::World;
fn main() {
    let json = std::fs::read_to_string(std::env::args().nth(1).unwrap()).unwrap();
    let export: serde_json::Value = serde_json::from_str(&json).unwrap();
    let generator = Generator::new(&json).unwrap();
    let mut c = Compiler::new(&export).unwrap();
    let names = ["tectonic:noise/raw_continents", "tectonic:noise/island/center_distance", "tectonic:noise/island/selector", "tectonic:noise/island/volcano/ridges", "tectonic:depth"];
    let ids: Vec<u32> = names.iter().map(|n| c.compile(&serde_json::Value::String(n.to_string()), Spot::Here).unwrap()).collect();
    let p = c.finish();
    let mut w = World::new(&p);
    let mut real = World::new(&generator.program);
    let (mut deep, mut near) = (0, 0);
    for e in export["examples"].as_array().unwrap() {
        let seed: i64 = e[0].as_str().unwrap().parse().unwrap();
        let (x, z) = (e[1].as_i64().unwrap() as i32, e[2].as_i64().unwrap() as i32);
        w.open(seed); w.go_to(&[x; LANES], 0, &[z; LANES]);
        let v: Vec<f32> = ids.iter().map(|&i| w.get(i)[0]).collect();
        real.open(seed);
        let h = generator.height(&mut real, x, z);
        let r = e[9].as_i64().unwrap() as i32;
        deep += i32::from(v[0] < -0.5); near += i32::from(v[0] < -0.5 && v[1] < 320.0);
        if h != r { let y: Vec<i32> = (-8..60).filter(|&y| { real.go_to(&[x; LANES], y, &[z; LANES]); real.is_positive(generator.density) & 1 != 0 }).collect(); println!("solid at {y:?}"); }
        if h != r || v[0] < -0.5 && v[1] < 320.0 { println!("{seed} {x} {z}: {h} real {r}, {v:?}, depth in game {}", e[7]); }
    }
    println!("{deep} deep ocean, {near} islands");
}
