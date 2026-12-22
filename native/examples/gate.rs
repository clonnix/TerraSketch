//! Tries cheaper first looks: how many of the good seeds they keep, and how many heights they need.
mod drawing;
use terrasketch::{terrain::Generator, random::nth_seed, world::World, search::{Kind, Probe, RANGE}};
fn rate(p:&Probe,h:f32,s:f32,sea:f32,off:f32,soft:f32)->f32{let a=(1.0-((h-p.height as f32).abs()-off)/soft).clamp(0.0,1.0);match p.kind{Kind::River=>if h<sea-1.0{if s>=sea{1.0}else{0.4}}else{(1.0-(h-sea)/40.0*(50.0/soft)).clamp(0.0,0.7)},_=>a}}
fn main(){let a:Vec<String>=std::env::args().collect();let n:i32=a[2].parse().unwrap();let g=Generator::new(&std::fs::read_to_string(&a[1]).unwrap()).unwrap();
let inf=g.influences();let total=inf.len();
let fewer:Vec<_>=a[3..].iter().map(|k|{let cut=total*k.parse::<usize>().unwrap()/100;let(p,e)=g.without(&inf,cut);println!("without {k}%: {} of {} layers, {} of {} tables, {e} blocks off (3 of 4)",p.octaves_per_place(),g.glimpse.octaves_per_place(),p.octaves,g.glimpse.octaves);p}).collect();
let s=drawing::large();let(c,r)=(s.columns,s.rows);let sea=g.sea_level as f32;
let used:Vec<&Probe>=s.probes.iter().collect();let coarse=s.coarse();
let xs:Vec<i32>=used.iter().map(|p|p.middle%c).collect();let zs:Vec<i32>=used.iter().map(|p|p.middle/c).collect();
let(x0,x1,z0,z1)=(xs.iter().min().unwrap()-RANGE,xs.iter().max().unwrap()+RANGE,zs.iter().min().unwrap()-RANGE,zs.iter().max().unwrap()+RANGE);
println!("grid {c}x{r}, probes in {x0}..{x1} {z0}..{z1}");
// lattice, moves apart, off added, softness, every nth probe, rivers
let mut names:Vec<String>=vec!["now (2 apart)".into()];let mut kinds=Vec::new();
for l in 0..=fewer.len(){for (step,mv) in [(3,2),(4,2),(4,4),(5,2),(6,2)]{for (off,soft) in [(0.0,50.0),(10.0,80.0),(0.0,120.0)]{for riv in [true,false]{
 let w=(x1-x0+step-1)/step+1;let h=(z1-z0+step-1)/step+1;names.push(format!("layers {l} lattice {step} moves {mv} off+{off} soft {soft} rivers {riv}: {} heights",w*h));kinds.push((l,step,mv,off,soft,riv,w,h));}}}}
let rows:Vec<Vec<f32>>=std::thread::scope(|sc|{let hs:Vec<_>=(0..2).map(|t|{let(g,s,fewer,kinds,used,coarse)=(&g,&s,&fewer,&kinds,&used,&coarse);sc.spawn(move||{
 let mut worlds:Vec<World>=std::iter::once(World::new(&g.glimpse)).chain(fewer.iter().map(World::new)).collect();
 let mut grids=vec![vec![0f32;(c*r) as usize];worlds.len()];let mut out=Vec::new();
 for i in (t..n).step_by(2){let seed=nth_seed(11,i);
  for (w,gr) in worlds.iter_mut().zip(&mut grids){w.open(seed);let cells:Vec<i32>=(z0..=z1.max(z0)).flat_map(|z|(x0..=x1).map(move|x|z*c+x)).collect();
   // the lattice may stick out a little: those cells are clamped below
   for ch in cells.chunks(8){let at=|l:usize|ch[l.min(ch.len()-1)];let x=std::array::from_fn(|l|s.origin_x+at(l)%c*s.step);let z=std::array::from_fn(|l|s.origin_z+at(l)/c*s.step);let h=g.estimates(w,&x,&z);for(k,&ce)in ch.iter().enumerate(){gr[ce as usize]=h[k] as f32}}}
  let g0=&grids[0];let ev=|probes:&mut dyn Iterator<Item=&Probe>,m:i32|->f32{let mut t=0.0;for p in probes{let si=if p.kind==Kind::River{g0[((p.left+m).clamp(0,c*r-1)) as usize].max(g0[((p.right+m).clamp(0,c*r-1)) as usize])}else{0.0};t+=p.weight*rate(p,g0[(p.middle+m) as usize],si,sea,p.height_off as f32,50.0)}t};
  let mut row=Vec::new();let(mut best,mut bc)=(0f32,0f32);
  for mz in (-RANGE..=RANGE).step_by(2){for mx in (-RANGE..=RANGE).step_by(2){best=best.max(ev(&mut used.iter().copied(),mz*c+mx));bc=bc.max(ev(&mut coarse.iter(),mz*c+mx))}}
  row.push(best);row.push(bc);
  for &(l,step,mv,off,soft,riv,w,h) in kinds{let gr=&grids[l];
   let lat:Vec<f32>=(0..h).flat_map(|j|(0..w).map(move|i|(i,j))).map(|(i,j)|gr[((z0+j*step).min(z1)*c+(x0+i*step).min(x1)) as usize]).collect();
   let mut b=0f32;
   for mz in (-RANGE..=RANGE).step_by(mv){for mx in (-RANGE..=RANGE).step_by(mv){let mut t=0.0;
    for p in used.iter().skip(1).step_by(2){if p.kind==Kind::River&&!riv{continue}let(x,z)=((p.middle%c+mx-x0) as f32/step as f32,(p.middle/c+mz-z0) as f32/step as f32);let(i,j)=((x as i32).min(w-2),(z as i32).min(h-2));let(fx,fz)=(x-i as f32,z-j as f32);let q=|i:i32,j:i32|lat[(j*w+i) as usize];
     let v=(q(i,j)*(1.0-fx)+q(i+1,j)*fx)*(1.0-fz)+(q(i,j+1)*(1.0-fx)+q(i+1,j+1)*fx)*fz;t+=p.weight*2.0*rate(p,v,1e9,sea,p.height_off as f32+off,soft)}b=b.max(t)}}
   row.push(b)}
  out.push(row)}out})}).collect();hs.into_iter().flat_map(|h|h.join().unwrap()).collect()});
let mut finals:Vec<f32>=rows.iter().map(|r|r[0]).collect();finals.sort_by(|a,b|b.total_cmp(a));
let good=[finals[rows.len()/200],finals[rows.len()/1000]];
let mut table=Vec::new();
for (k,name) in names.iter().enumerate(){let mut o:Vec<usize>=(0..rows.len()).collect();o.sort_by(|&a,&b|rows[b][k+1].total_cmp(&rows[a][k+1]));
 let kept=|q:f32,g:f32|{let m=(rows.len() as f32*q) as usize;o[..m].iter().filter(|&&i|rows[i][0]>g).count() as f32/finals.iter().filter(|&&x|x>g).count() as f32*100.0};
 table.push((kept(0.1,good[1])+kept(0.05,good[1]),format!("{name:75} keeps of the best 1 in 200 | 1 in 1000 at 2% {:3.0} {:3.0}  5% {:3.0} {:3.0}  10% {:3.0} {:3.0}  20% {:3.0} {:3.0}",kept(0.02,good[0]),kept(0.02,good[1]),kept(0.05,good[0]),kept(0.05,good[1]),kept(0.1,good[0]),kept(0.1,good[1]),kept(0.2,good[0]),kept(0.2,good[1]))));}
println!("{}",table[0].1);let mut rest=table.split_off(1);
for l in 0..=a.len()-3{for st in ["lattice 3","lattice 4 moves 2","lattice 4 moves 4","lattice 5","lattice 6"]{let key=format!("layers {l} {st}");let mut m:Vec<_>=rest.iter().filter(|t|t.1.starts_with(&key)).collect();m.sort_by(|a,b|b.0.total_cmp(&a.0));for t in m.iter().take(1){println!("{}",t.1)}}}
rest.clear();}
