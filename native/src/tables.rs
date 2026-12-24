//! Replaces most of a formula by tables, which a graphics card reads as pictures.
//!
//! Many parts of a formula only depend on one, two or three numbers, no matter how many steps they have. A card finds a
//! place in a picture, and everything between the points around it, in a single step. This is only for sorting out seeds,
//! because such a table is a little off between its points.

use crate::gpu::float;
use crate::kernel::{CURVES, Kernel};
use crate::program::{Id, Program, SplineValue, Step};
use std::collections::HashMap;
use std::fmt::Write;

/// How many numbers a table can depend on.
const MOST_AXES: usize = 3;
/// How many ways to cut off the part below a step are kept.
const MOST_CUTS: usize = 16;
/// About how many steps reading a table with one, two or three axes is worth.
const TABLE_WORK: [f32; MOST_AXES] = [10.0, 12.0, 24.0];
/// Reading several numbers at the same place is hardly more work than one of them, and parts of a spline are like that.
const TOGETHER: f32 = 0.3;
/// How many points a table has along each axis, for one, two and three of them. Later ones are for formulas that need more.
const SIZES: [&[[usize; 3]]; MOST_AXES] = [&[[1024, 1, 1]], &[[128, 128, 1], [256, 256, 1]], &[[32, 32, 32], [64, 64, 64]]];
/// Which part of the examples can be outside of a table on each side. Far away, many formulas do not change anymore.
const OUTSIDE: [f32; 4] = [0.0, 0.005, 0.05, 0.2];
/// How far off a table can usually be, compared to how different its numbers are. The first size that is good enough is used.
const GOOD_ERROR: f32 = 0.02;
const LARGEST_ERROR: f32 = 0.1;
/// Every graphics card can read 16 pictures in one program. Tables with fewer axes share theirs, so this is for the others.
const MOST_SOLID: usize = 12;

/// A picture with four numbers at every point.
pub struct Table {
    pub size: [usize; 3],
    pub kind: Kind,
    pub numbers: Vec<f32>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    /// Every row is a table with one axis.
    Lines,
    /// Every layer is a table with two axes.
    Layers,
    /// A single table with three axes.
    Solid,
}

/// One step of a formula, without anything that says where its numbers come from.
#[derive(Clone, Debug)]
enum Part {
    Constant(f32),
    /// Something that has to be calculated for every place, such as noise. Its number is the step of the program.
    Read(Id),
    Math(Step),
    /// How much of a spline a spline within it is, and what is left when all of those are zero.
    Share { spline: usize, inner: usize },
    Rest { spline: usize },
    /// Pairs of numbers that belong together, and the last one as it is.
    Total,
    /// Which height the depth means.
    Height,
    /// One of the curves of the drawing for this height.
    Curve(usize),
}

struct Node {
    part: Part,
    from: Vec<usize>,
}

pub struct Graph<'a> {
    program: &'a Program,
    steps: &'a [(f32, f32)],
    kernel: &'a Kernel,
    nodes: Vec<Node>,
    /// Which node belongs to a step of the program, and to a spline.
    of_step: HashMap<Id, usize>,
    of_spline: HashMap<usize, usize>,
}

/// The part of a spline that a place is in, with the first and last point for those outside.
fn part_of(locations: &[f32], at: f32) -> (usize, usize, bool) {
    let count = locations.partition_point(|&location| location <= at);
    (count.saturating_sub(1), count.min(locations.len() - 1), count == 0 || count == locations.len())
}

impl<'a> Graph<'a> {
    /// `is_read` says which steps are something else than a calculation, and `constant` which of those are always the same.
    pub fn new(program: &'a Program, root: Id, steps: &'a [(f32, f32)], kernel: &'a Kernel, constant: &dyn Fn(Id) -> Option<f32>, is_read: &dyn Fn(Id) -> bool) -> Self {
        let mut graph = Self { program, steps, kernel, nodes: Vec::new(), of_step: HashMap::new(), of_spline: HashMap::new() };
        let depth = graph.add_step(root, constant, is_read);
        let height = graph.add(Part::Height, vec![depth]);
        (0..CURVES).for_each(|curve| { graph.add(Part::Curve(curve), vec![height]); });
        graph
    }

    fn add(&mut self, part: Part, from: Vec<usize>) -> usize {
        let known: Option<Vec<f32>> = from.iter().map(|&node| if let Part::Constant(value) = self.nodes[node].part { Some(value) } else { None }).collect();
        let node = match known {
            Some(values) if !matches!(part, Part::Read(_)) => Node { part: Part::Constant(self.result(&part, &values)), from: Vec::new() },
            _ => Node { part, from },
        };
        self.nodes.push(node);
        self.nodes.len() - 1
    }

    fn add_step(&mut self, id: Id, constant: &dyn Fn(Id) -> Option<f32>, is_read: &dyn Fn(Id) -> bool) -> usize {
        if let Some(&node) = self.of_step.get(&id) {
            return node;
        }

        let step = &self.program.nodes[id as usize].step;
        let node = if let Some(value) = constant(id) {
            self.add(Part::Constant(value), Vec::new())
        } else if is_read(id) {
            // Things that others are moved by have to be known, too.
            let mut inner = Vec::new();
            if !matches!(step, Step::Cells { .. } | Step::Moved { .. }) {
                self.program.uses(step, &mut |id| inner.push(id));
            } else if let Step::Moved { by, .. } = step {
                inner.extend(by);
            }
            let from = inner.into_iter().map(|id| self.add_step(id, constant, is_read)).collect();
            self.add(Part::Read(id), from)
        } else if let Step::Spline { spline } = *step {
            self.add_spline(spline, constant, is_read)
        } else {
            let mut inner = Vec::new();
            self.program.uses(step, &mut |id| inner.push(id));
            let from = inner.into_iter().map(|id| self.add_step(id, constant, is_read)).collect();
            self.add(Part::Math(step.clone()), from)
        };
        self.of_step.insert(id, node);
        node
    }

    fn add_spline(&mut self, index: usize, constant: &dyn Fn(Id) -> Option<f32>, is_read: &dyn Fn(Id) -> bool) -> usize {
        if let Some(&node) = self.of_spline.get(&index) {
            return node;
        }

        let spline = &self.program.splines[index];
        let at = self.add_step(spline.coordinate, constant, is_read);
        let mut inner: Vec<usize> = spline.values.iter().filter_map(|value| if let SplineValue::Spline(inner) = *value { Some(inner) } else { None }).collect();
        inner.sort_unstable();
        inner.dedup();
        let mut from = Vec::new();

        for inner in inner {
            let value = self.add_spline(inner, constant, is_read);
            let share = self.add(Part::Share { spline: index, inner }, vec![at]);
            from.extend([share, value]);
        }

        from.push(self.add(Part::Rest { spline: index }, vec![at]));
        let node = if from.len() == 1 { from[0] } else { self.add(Part::Total, from) };
        self.of_spline.insert(index, node);
        node
    }

    fn result(&self, part: &Part, from: &[f32]) -> f32 {
        let a = from.first().copied().unwrap_or(0.0);
        match *part {
            Part::Constant(value) => value,
            Part::Read(_) => 0.0,
            Part::Share { spline, inner } => {
                let spline = &self.program.splines[spline];
                let (low, high, is_outside) = part_of(&spline.locations, a);
                let is_inner = |point: usize| f32::from(u8::from(matches!(spline.values[point], SplineValue::Spline(other) if other == inner)));
                if is_outside { return is_inner(low); }
                let t = (a - spline.locations[low]) / (spline.locations[high] - spline.locations[low]);
                let share = t * t * (3.0 - 2.0 * t);
                is_inner(low) * (1.0 - share) + is_inner(high) * share
            }
            Part::Rest { spline } => {
                let spline = &self.program.splines[spline];
                let (low, high, is_outside) = part_of(&spline.locations, a);
                let value = |point: usize| if let SplineValue::Constant(value) = spline.values[point] { value } else { 0.0 };
                let away = a - spline.locations[low];
                if is_outside { return value(low) + spline.slopes[low] * away; }
                let width = spline.locations[high] - spline.locations[low];
                let t = away / width;
                let share = t * t * (3.0 - 2.0 * t);
                value(low) * (1.0 - share) + value(high) * share + t * (1.0 - t) * ((1.0 - t) * spline.slopes[low] - t * spline.slopes[high]) * width
            }
            Part::Total => from.chunks(2).map(|pair| if let [share, value] = pair { share * value } else { pair[0] }).sum(),
            Part::Height => {
                let after = self.steps.partition_point(|step| step.0 <= a);
                if after == 0 || after == self.steps.len() { return self.steps[after.saturating_sub(1)].1; }
                let (low, high) = (self.steps[after - 1], self.steps[after]);
                low.1 + (a - low.0) / (high.0 - low.0) * (high.1 - low.1)
            }
            Part::Curve(curve) => self.kernel.at(a)[curve],
            Part::Math(ref step) => match *step {
                Step::Add(..) => a + from[1],
                Step::Multiply(..) => a * from[1],
                Step::Least(..) => a.min(from[1]),
                Step::Most(..) => a.max(from[1]),
                Step::Linear(_, factor, extra) => a * factor + extra,
                Step::Absolute(_) => a.abs(),
                Step::Square(_) => a * a,
                Step::Cube(_) => a * a * a,
                Step::ShrinkNegative(_, factor) => if a > 0.0 { a } else { a * factor },
                Step::Squeeze(_) => {
                    let a = a.clamp(-1.0, 1.0);
                    a * 0.5 - a * a * a / 24.0
                }
                Step::Clamp(_, low, high) => a.max(low).min(high),
                Step::Root(_) => a.abs().sqrt().copysign(a),
                Step::Inverse(_) => a.recip(),
                Step::Mix(..) => from[1] + (from[2] - from[1]) * a.clamp(0.0, 1.0),
                Step::Sine(_) => a.sin(),
                Step::Cosine(_) => a.cos(),
                Step::Floor(_) => a.floor(),
                Step::Ceiling(_) => a.ceil(),
                Step::Range { low, high, .. } => if a >= low && a < high { from[1] } else { from[2] },
                _ => 0.0,
            },
        }
    }

    /// Steps that only calculate something with the results of others.
    pub fn is_math(step: &Step) -> bool {
        matches!(step, Step::Add(..) | Step::Multiply(..) | Step::Least(..) | Step::Most(..) | Step::Linear(..) | Step::Absolute(_) | Step::Square(_) | Step::Cube(_) | Step::ShrinkNegative(..)
            | Step::Squeeze(_) | Step::Clamp(..) | Step::Root(_) | Step::Inverse(_) | Step::Mix(..) | Step::Sine(_) | Step::Cosine(_) | Step::Floor(_) | Step::Ceiling(_) | Step::Range { .. } | Step::Spline { .. })
    }

    /// The steps that have to be calculated for every place.
    pub fn reads(&self) -> Vec<Id> {
        self.nodes.iter().filter_map(|node| if let Part::Read(id) = node.part { Some(id) } else { None }).collect()
    }

    /// How a node looks as code, if it is not in a table.
    fn code(&self, node: &Node) -> String {
        let name = |i: usize| self.name(node.from[i]);
        match node.part {
            Part::Constant(value) => float(value),
            Part::Total => node.from.chunks(2).map(|pair| if let &[share, value] = pair { format!("{} * {}", self.name(share), self.name(value)) } else { self.name(pair[0]) }).collect::<Vec<_>>().join(" + "),
            Part::Math(ref step) => {
                let a = name(0);
                match *step {
                    Step::Add(..) => format!("{a} + {}", name(1)),
                    Step::Multiply(..) => format!("{a} * {}", name(1)),
                    Step::Least(..) => format!("min({a}, {})", name(1)),
                    Step::Most(..) => format!("max({a}, {})", name(1)),
                    Step::Linear(_, factor, extra) => format!("{a} * {} + {}", float(factor), float(extra)),
                    Step::Absolute(_) => format!("abs({a})"),
                    Step::Square(_) => format!("{a} * {a}"),
                    Step::Cube(_) => format!("{a} * {a} * {a}"),
                    Step::ShrinkNegative(_, factor) => format!("{a} > 0.0 ? {a} : {a} * {}", float(factor)),
                    Step::Squeeze(_) => format!("clamp({a}, -1.0, 1.0) * (0.5 - clamp({a}, -1.0, 1.0) * clamp({a}, -1.0, 1.0) / 24.0)"),
                    Step::Clamp(_, low, high) => format!("min(max({a}, {}), {})", float(low), float(high)),
                    Step::Root(_) => format!("sign({a}) * sqrt(abs({a}))"),
                    Step::Inverse(_) => format!("1.0 / {a}"),
                    Step::Mix(..) => format!("mix({}, {}, clamp({a}, 0.0, 1.0))", name(1), name(2)),
                    Step::Sine(_) => format!("sin({a})"),
                    Step::Cosine(_) => format!("cos({a})"),
                    Step::Floor(_) => format!("floor({a})"),
                    Step::Ceiling(_) => format!("ceil({a})"),
                    Step::Range { low, high, .. } => format!("{a} >= {} && {a} < {} ? {} : {}", float(low), float(high), name(1), name(2)),
                    _ => "0.0".into(),
                }
            }
            Part::Read(_) | Part::Share { .. } | Part::Rest { .. } | Part::Height | Part::Curve(_) => "0.0".into(),
        }
    }

    /// About how many steps a card needs for a node itself. Splines and heights always become tables.
    fn work(&self, node: &Node) -> f32 {
        match node.part {
            Part::Constant(_) | Part::Read(_) => 0.0,
            Part::Share { .. } | Part::Rest { .. } | Part::Height | Part::Curve(_) => 1e6,
            Part::Total => (node.from.len() / 2) as f32,
            Part::Math(ref step) => match step {
                Step::Mix(..) | Step::ShrinkNegative(..) => 3.0,
                Step::Range { .. } | Step::Squeeze(_) => 4.0,
                Step::Root(_) | Step::Inverse(_) | Step::Sine(_) | Step::Cosine(_) => 6.0,
                _ => 1.0,
            },
        }
    }

    fn name(&self, node: usize) -> String {
        match self.nodes[node].part {
            Part::Constant(value) => float(value),
            // The code for these is written somewhere else.
            Part::Read(id) => format!("v{id}"),
            _ => format!("e{node}"),
        }
    }

    /// The sets of up to three nodes that everything about a node follows from.
    fn cuts(&self) -> Vec<Vec<Vec<usize>>> {
        let mut all: Vec<Vec<Vec<usize>>> = Vec::with_capacity(self.nodes.len());

        for (i, node) in self.nodes.iter().enumerate() {
            if let Part::Constant(_) = node.part {
                all.push(vec![Vec::new()]);
                continue;
            }

            let mut found: Vec<Vec<usize>> = vec![Vec::new()];

            if matches!(node.part, Part::Read(_)) {
                found.clear();
            }

            for &from in &node.from {
                let mut next: Vec<Vec<usize>> = Vec::new();

                for one in &found {
                    for two in &all[from] {
                        let mut both: Vec<usize> = one.iter().chain(two).copied().collect();
                        both.sort_unstable();
                        both.dedup();

                        if both.len() <= MOST_AXES && !next.contains(&both) {
                            next.push(both);
                        }
                    }
                }

                // The earliest ones cover the most.
                next.sort_by_key(|cut| (cut.iter().sum::<usize>(), cut.len()));
                next.truncate(MOST_CUTS);
                found = next;
            }

            found.push(vec![i]);
            all.push(found);
        }

        all
    }

    /// What a node is for some numbers of the cut below it. `values` has room for all nodes.
    fn follow(&self, order: &[usize], values: &mut [f32]) {
        let mut from = Vec::new();

        for &node in order {
            from.clear();
            from.extend(self.nodes[node].from.iter().map(|&from| values[from]));
            values[node] = self.result(&self.nodes[node].part, &from);
        }
    }

    /// The nodes between a cut and some others, in the order that they have to be calculated.
    fn between(&self, cut: &[usize], ends: &[usize]) -> Vec<usize> {
        let mut needed = vec![false; self.nodes.len()];
        ends.iter().for_each(|&end| needed[end] = true);

        for i in (0..self.nodes.len()).rev() {
            if needed[i] && !cut.contains(&i) {
                self.nodes[i].from.iter().for_each(|&from| needed[from] = true);
            }
        }

        (0..self.nodes.len()).filter(|&i| needed[i] && !cut.contains(&i)).collect()
    }

    fn constants(&self) -> Vec<f32> {
        self.nodes.iter().map(|node| if let Part::Constant(value) = node.part { value } else { 0.0 }).collect()
    }

    /// Finds the size and the place of a table by reading it at all examples, and says how far off it is.
    fn fit(&self, cut: &[usize], ends: &[usize], examples: &[Vec<f32>]) -> (f32, [usize; 3], Vec<[f32; 2]>) {
        let order = self.between(cut, ends);
        let mut values = self.constants();
        let sorted: Vec<Vec<f32>> = cut.iter().map(|&axis| {
            let mut list: Vec<f32> = examples.iter().map(|example| example[axis]).collect();
            list.sort_unstable_by(f32::total_cmp);
            list
        }).collect();
        let spread: Vec<f32> = ends.iter().map(|&end| {
            let average = examples.iter().map(|example| example[end]).sum::<f32>() / examples.len() as f32;
            (examples.iter().map(|example| (example[end] - average).powi(2)).sum::<f32>() / examples.len() as f32).sqrt().max(1e-9)
        }).collect();
        let mut best = (f32::INFINITY, SIZES[cut.len() - 1][0], Vec::new());

        for &size in SIZES[cut.len() - 1] {
            for outside in OUTSIDE {
                let axes: Vec<[f32; 2]> = sorted.iter().map(|list| {
                    let skipped = ((list.len() - 1) as f32 * outside) as usize;
                    let (low, high) = (list[skipped], list[list.len() - 1 - skipped]);
                    // Other places can be a bit further away than the examples.
                    let more = if outside == 0.0 { (high - low) * 0.08 } else { 0.0 };
                    [low - more, (high + more).max(low - more + 1e-6)]
                }).collect();
                let mut wrong = vec![0.0f32; ends.len()];

                for example in examples {
                    let place: Vec<(f32, f32)> = cut.iter().zip(&axes).zip(size).map(|((&axis, [low, high]), points)| {
                        let at = ((example[axis] - low) / (high - low)).clamp(0.0, 1.0) * (points - 1) as f32;
                        (at.floor().min((points - 2) as f32), at - at.floor().min((points - 2) as f32))
                    }).collect();
                    let mut read = vec![0.0f32; ends.len()];

                    for corner in 0..1 << cut.len() {
                        let mut weight = 1.0;

                        for (i, &(cell, part)) in place.iter().enumerate() {
                            let is_far = corner >> i & 1;
                            weight *= if is_far == 1 { part } else { 1.0 - part };
                            values[cut[i]] = axes[i][0] + (cell + is_far as f32) / (size[i] - 1) as f32 * (axes[i][1] - axes[i][0]);
                        }

                        if weight > 0.0 {
                            self.follow(&order, &mut values);
                            read.iter_mut().zip(ends).for_each(|(read, &end)| *read += weight * values[end]);
                        }
                    }

                    wrong.iter_mut().zip(&read).zip(ends).for_each(|((wrong, read), &end)| *wrong += (read - example[end]).powi(2));
                }

                let error = wrong.iter().zip(&spread).map(|(wrong, spread)| (wrong / examples.len() as f32).sqrt() / spread).fold(0.0, f32::max);

                if error < best.0 {
                    best = (error, size, axes);
                }
            }

            if best.0 <= GOOD_ERROR {
                break;
            }
        }

        best
    }

    /// Decides what becomes a table, and writes code that ends with the curves of the drawing. `examples` has the numbers of the
    /// steps from [`Self::reads`] for some places, and `read` the code for one of those, with the steps that it needs by name
    /// and that were not needed before.
    pub fn write(&self, examples: &[Vec<f32>], read: &mut dyn FnMut(Id) -> Result<(Vec<Id>, String), String>) -> Result<(String, Vec<Table>), String> {
        let ids = self.reads();
        let all: Vec<usize> = (0..self.nodes.len()).collect();
        let order: Vec<usize> = all.iter().copied().filter(|&i| !matches!(self.nodes[i].part, Part::Read(_) | Part::Constant(_))).collect();
        let examples: Vec<Vec<f32>> = examples.iter().map(|example| {
            let mut values = self.constants();
            ids.iter().zip(example).for_each(|(id, &value)| values[self.of_step[id]] = value);
            self.follow(&order, &mut values);
            values
        }).collect();
        let cuts = self.cuts();
        let mut bad: Vec<(Vec<usize>, usize)> = Vec::new();
        let mut dear = 1.0;

        loop {
            // The cheapest way to know every node, if everything below it is also known in the cheapest way.
            let mut readers = vec![0usize; self.nodes.len()];
            self.nodes.iter().for_each(|node| node.from.iter().for_each(|&from| readers[from] += 1));
            let mut work = vec![0.0f32; self.nodes.len()];
            let mut ways: Vec<Option<&Vec<usize>>> = vec![None; self.nodes.len()];

            for (i, node) in self.nodes.iter().enumerate() {
                let below = |list: &[usize]| list.iter().map(|&from| work[from] / readers[from].max(1) as f32).sum::<f32>();
                let mut best = (self.work(node) + below(&node.from), None);

                for cut in cuts[i].iter().filter(|cut| !cut.is_empty() && cut[..] != [i]) {
                    let share = if matches!(node.part, Part::Share { .. } | Part::Rest { .. } | Part::Curve(_)) { TOGETHER } else { 1.0 };
                    let own = TABLE_WORK[cut.len() - 1] * share * dear + if bad.iter().any(|bad| bad.1 == i && bad.0 == *cut) { 1e5 } else { 0.0 };

                    if own + below(cut) < best.0 {
                        best = (own + below(cut), Some(cut));
                    }
                }

                (work[i], ways[i]) = best;
            }

            let mut needed = vec![false; self.nodes.len()];
            needed[self.nodes.len() - CURVES..].fill(true);

            for i in (0..self.nodes.len()).rev().filter(|&i| !matches!(self.nodes[i].part, Part::Constant(_))) {
                if needed[i] {
                    ways[i].unwrap_or(&self.nodes[i].from).iter().for_each(|&from| needed[from] = true);
                }
            }

            // Those with the same axes can share a table, with up to four numbers at each point.
            let mut groups: Vec<(&Vec<usize>, Vec<usize>)> = Vec::new();

            for i in (0..self.nodes.len()).filter(|&i| needed[i]) {
                let Some(cut) = ways[i] else { continue };

                match groups.iter_mut().find(|group| group.0 == cut && group.1.len() < 4) {
                    Some(group) => group.1.push(i),
                    None => groups.push((cut, vec![i])),
                }
            }

            if groups.iter().filter(|group| group.0.len() == MOST_AXES).count() > MOST_SOLID {
                dear *= 1.5;

                if dear > 1e4 {
                    return Err("the formula needs too many tables".into());
                }

                continue;
            }

            let fits: Vec<_> = groups.iter().map(|(cut, ends)| self.fit(cut, ends, &examples)).collect();
            let before = bad.len();

            for ((cut, ends), fit) in groups.iter().zip(&fits) {
                if fit.0 > LARGEST_ERROR {
                    for &end in ends {
                        // One that is already known to be bad is still the best way.
                        if !bad.iter().any(|bad| bad.1 == end && bad.0 == **cut) {
                            bad.push(((*cut).clone(), end));
                        }
                    }
                }
            }

            if bad.len() > before {
                continue;
            }

            let mut code = String::new();
            let mut tables: Vec<Table> = Vec::new();

            for i in (0..self.nodes.len()).filter(|&i| needed[i]) {
                if let Part::Read(id) = self.nodes[i].part {
                    let (before, value) = read(id)?;

                    for other in before {
                        if let Some(&node) = self.of_step.get(&other).filter(|&&node| !matches!(self.nodes[node].part, Part::Read(_))) {
                            let _ = writeln!(code, "    float v{other} = {};", self.name(node));
                        }
                    }

                    let _ = writeln!(code, "    float v{id} = {value};");
                } else if let Some(group) = groups.iter().position(|group| group.1.contains(&i)) {
                    let (cut, ends) = &groups[group];
                    let (_, size, axes) = &fits[group];
                    let channel = ends.iter().position(|&end| end == i).unwrap_or(0);

                    if channel == 0 {
                        let mut place: Vec<String> = cut.iter().zip(axes).zip(size).map(|((&axis, [low, high]), &points)| {
                            // The first and the last point are half of one away from the edges.
                            let scale = (points - 1) as f32 / points as f32 / (high - low);
                            format!("{} * {} + {}", self.name(axis), float(scale), float(0.5 / points as f32 - low * scale))
                        }).collect();
                        let kind = [Kind::Lines, Kind::Layers, Kind::Solid][cut.len() - 1];
                        let numbers = self.numbers(cut, ends, *size, axes);
                        let picture = tables.iter().position(|table| kind != Kind::Solid && table.kind == kind && table.size[0] == size[0]).unwrap_or_else(|| {
                            tables.push(Table { size: [size[0], if kind == Kind::Lines { 0 } else { size[1] }, if kind == Kind::Layers { 0 } else { size[2] }], kind, numbers: Vec::new() });
                            tables.len() - 1
                        });
                        let table = &mut tables[picture];
                        table.numbers.extend(numbers);

                        match kind {
                            // How many rows there are is only known at the end.
                            Kind::Lines => {
                                place.push(format!("{}.5 / ROWS_{picture}", table.size[1]));
                                table.size[1] += 1;
                            }
                            Kind::Layers => {
                                place.push(float(table.size[2] as f32));
                                table.size[2] += 1;
                            }
                            Kind::Solid => {}
                        }

                        let _ = writeln!(code, "    vec4 t{group} = textureLod(table_{picture}, vec{}({}), 0.0);", place.len(), place.join(", "));
                    }

                    let _ = writeln!(code, "    float e{i} = t{group}.{};", ["x", "y", "z", "w"][channel]);
                } else if !matches!(self.nodes[i].part, Part::Constant(_)) {
                    let _ = writeln!(code, "    float e{i} = {};", self.code(&self.nodes[i]));
                }
            }

            let last: Vec<String> = (self.nodes.len() - CURVES..self.nodes.len()).map(|node| self.name(node)).collect();
            let _ = writeln!(code, "    return vec4({});", last.join(", "));
            if std::env::var("TABLES").is_ok() {
                for ((cut, ends), fit) in groups.iter().zip(&fits) {
                    eprintln!("{} -> {} numbers, size {:?}, {:.2} % off", cut.iter().map(|&axis| self.name(axis)).collect::<Vec<_>>().join(", "), ends.len(), fit.1, fit.0 * 100.0);
                }
            }

            for (i, table) in tables.iter().enumerate().filter(|(_, table)| table.kind == Kind::Lines) {
                code = code.replace(&format!("ROWS_{i}"), &format!("{}.0", table.size[1]));
            }

            return Ok((code, tables));
        }
    }

    /// Four numbers for every point of a table.
    fn numbers(&self, cut: &[usize], ends: &[usize], size: [usize; 3], axes: &[[f32; 2]]) -> Vec<f32> {
        let order = self.between(cut, ends);
        let place = |axis: usize, point: usize| axes[axis][0] + point as f32 / (size[axis] - 1) as f32 * (axes[axis][1] - axes[axis][0]);
        let rows: Vec<(usize, usize)> = (0..size[2]).flat_map(|z| (0..size[1]).map(move |y| (y, z))).collect();
        let threads = std::thread::available_parallelism().map_or(1, |threads| threads.get() * 3 / 4).max(1);
        let work = |rows: &[(usize, usize)]| {
            let mut values = self.constants();
            let mut numbers = Vec::with_capacity(rows.len() * size[0] * 4);

            for &(y, z) in rows {
                if cut.len() > 1 { values[cut[1]] = place(1, y); }
                if cut.len() > 2 { values[cut[2]] = place(2, z); }

                for x in 0..size[0] {
                    values[cut[0]] = place(0, x);
                    self.follow(&order, &mut values);
                    numbers.extend((0..4).map(|i| ends.get(i).map_or(0.0, |&end| values[end])));
                }
            }

            numbers
        };
        std::thread::scope(|scope| {
            let workers: Vec<_> = rows.chunks(rows.len().div_ceil(threads)).map(|rows| scope.spawn(|| work(rows))).collect();
            workers.into_iter().flat_map(|worker| worker.join().unwrap_or_default()).collect()
        })
    }
}
