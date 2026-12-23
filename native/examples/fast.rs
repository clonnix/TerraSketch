//! Compares the ported noise with numbers from the original library: fast numbers.txt
use terrasketch::cells::Wanted::*;
use terrasketch::fast::*;
fn main() {
    let mut all = std::collections::BTreeMap::new();
    for line in std::fs::read_to_string(std::env::args().nth(1).unwrap()).unwrap().lines() {
        let w: Vec<&str> = line.split(' ').collect();
        let m: usize = w[2].parse().unwrap();
        let kind = match w[0] { "3" => FastKind::Perlin, "1" => FastKind::Simplex, _ => FastKind::Cells { metric: [FastMetric::Straight, FastMetric::Squared, FastMetric::Manhattan, FastMetric::Hybrid][m % 4], wanted: [Value, First, Second, Sum, Difference, Product, Quotient][m / 4], jitter: w[8].parse().unwrap() } };
        let fractal = [Fractal::None, Fractal::Sum, Fractal::Ridged, Fractal::PingPong][w[1].parse::<usize>().unwrap()];
        let shape = FastShape { kind, fractal, frequency: w[4].parse().unwrap(), salt: 0, octaves: w[5].parse().unwrap(), lacunarity: w[6].parse().unwrap(), gain: w[7].parse().unwrap() };
        let value = shape.at(w[3].parse().unwrap(), w[9].parse().unwrap(), w[10].parse().unwrap(), w[11].parse().unwrap());
        let real = f32::from_bits(w[12].parse::<i32>().unwrap() as u32);
        let entry = all.entry((w[0].to_owned(), w[1].to_owned())).or_insert((0, 0, 0f32));
        entry.0 += 1; entry.1 += i32::from(value == real); entry.2 = entry.2.max((value - real).abs());
    }
    println!("{all:?}");
}
