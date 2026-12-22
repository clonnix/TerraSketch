//! How many times a group of 32 threads of a graphics card calculates heights for a seed, in different orders of work.
#[allow(dead_code)]
mod drawing;

use std::collections::HashSet;
use terrasketch::search::{Kind, RANGE};
use terrasketch::terrain::Generator;
use terrasketch::world::World;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    let generator = Generator::new(&std::fs::read_to_string(&arguments[1]).unwrap()).unwrap();
    let sea = generator.sea_level;
    for (name, sketch) in [("small", drawing::drawing(1)), ("large", drawing::large())] {
        let seeds = 300;
        let mut world = World::new(&generator.glimpse);
        let grids: Vec<Vec<i32>> = (0..seeds).map(|seed| {
            world.open(seed);
            let cells: Vec<i32> = (0..sketch.columns * sketch.rows).collect();
            cells.chunks(8).flat_map(|c| {
                let at = |lane: usize| c[lane.min(c.len() - 1)];
                generator.estimates(&mut world, &std::array::from_fn(|l| sketch.origin_x + at(l) % sketch.columns * sketch.step), &std::array::from_fn(|l| sketch.origin_z + at(l) / sketch.columns * sketch.step)).into_iter().take(c.len()).collect::<Vec<_>>()
            }).collect()
        }).collect();
        for needed in [0.4f32, 0.5, 0.6, 0.7] {
            // Which moves are left before every probe.
            let mut old = 0; let mut heights = 0; let mut news = [0; 3]; let mut queued = [0; 3]; let mut turns = [0; 3]; let mut done = [0; 3]; let mut looked = 0; let mut survived = 0;
            for grid in &grids {
                let mut moves: Vec<(i32, f32)> = (-RANGE..=RANGE).step_by(2).flat_map(|z| (-RANGE..=RANGE).step_by(2).map(move |x| (z, x))).map(|(z, x)| (z * sketch.columns + x, 0.0)).collect();
                let mut left = 1.0; let mut before = Vec::new();
                for probe in &sketch.probes {
                    before.push(moves.iter().map(|m| m.0).collect::<Vec<_>>());
                    left -= probe.weight;
                    let sided = matches!(probe.kind, Kind::River | Kind::Canyon);
                    moves.retain_mut(|m| {
                        let at = |c: i32| grid[(c + m.0) as usize];
                        let h = at(probe.middle);
                        let off = (1.0 - ((h - probe.height).abs() - probe.height_off) as f32 / 50.0).clamp(0.0, 1.0);
                        if probe.required && !(h >= probe.height - probe.height_off - 25 && h <= probe.height + probe.height_off) { return false; }
                        let r = if sided { if h < sea - 1 { if at(probe.left).max(at(probe.right)) >= sea { 1.0 } else { 0.4 } } else { (1.0 - (h - sea) as f32 / 40.0).clamp(0.0, 0.7) } } else { off };
                        m.1 += r * probe.weight; m.1 + left > needed
                    });
                    if moves.is_empty() { break; }
                }
                looked += before.len(); survived += i32::from(!moves.is_empty());
                let cells = |p: usize| { let q = &sketch.probes[p]; if matches!(q.kind, Kind::River | Kind::Canyon) { vec![q.middle, q.left, q.right] } else { vec![q.middle] } };
                let mut known = HashSet::new();
                for (p, moves) in before.iter().enumerate() { for cell in cells(p) { for group in moves.chunks(32) {
                    let unknown = group.iter().filter(|&&m| known.insert(cell + m)).count(); heights += unknown; old += i32::from(unknown > 0);
                } } }
                for (n, target) in [16usize, 32, 64].into_iter().enumerate() {
                    let mut known = HashSet::new(); let mut ready = 0;
                    for (p, moves) in before.iter().enumerate() {
                        if p < ready { continue; }
                        let mut list = cells(p); ready = p + 1;
                        while ready < sketch.probes.len() && (list.len() + cells(ready).len()) * moves.len() <= target { list.extend(cells(ready)); ready += 1; }
                        let items: Vec<i32> = list.iter().flat_map(|c| moves.iter().map(move |m| c + m)).collect();
                        for group in items.chunks(32) { let u = group.iter().filter(|&&c| known.insert(c)).count(); news[n] += i32::from(u > 0); }
                    }
                }
                for (n, size) in [1usize, 32, 64].into_iter().enumerate() {
                    let mut known = HashSet::new();
                    for (p, moves) in before.iter().enumerate() {
                        let mut queue = 0;
                        for cell in cells(p) { for m in moves { queue += usize::from(known.insert(cell + m)); } }
                        if queue == 0 { continue; }
                        let full = queue.div_ceil(size) * size;
                        'fill: for next in p + 1..sketch.probes.len().min(p + 9) { for cell in cells(next) { for m in moves { if queue == full { break 'fill; } queue += usize::from(known.insert(cell + m)); } } }
                        queued[n] += queue.div_ceil(32) as i32; turns[n] += 1; done[n] += queue;
                    }
                }
            }
            let per = |n: i32| n as f32 / seeds as f32;
            println!("{name} {needed}: {:.1} probes, {:.2} survive, {:.0} heights, rounds of 32: now {:.1}, filled up to 16/32/64: {:.1} {:.1} {:.1}", looked as f32 / seeds as f32, per(survived), heights as f32 / seeds as f32, per(old), per(news[0]), per(news[1]), per(news[2]));
            println!("    collected first, filled up to 1/32/64: {:.1?} rounds in {:.1?} turns, {:.0?} heights", queued.map(per), turns.map(per), done.map(|n| n as f32 / seeds as f32));
        }
    }
}
