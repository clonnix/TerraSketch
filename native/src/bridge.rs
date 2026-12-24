//! What the Java side calls. Every handle is a pointer that Java gives back once it is done with it.

use crate::noise::LANES;
use crate::search::{EXACT_CELLS, EXACT_STEP, FINE_CELLS, FINE_STEP, Kind, Probe, SIEVE_CELLS, SIEVE_STEP, Scout, Sketch};
use crate::tables::Table;
use crate::terrain::Generator;
use crate::world::World;
use crate::random::{Positions, nth_seed};
use jni::JNIEnv;
use jni::objects::{JClass, JFloatArray, JIntArray, JLongArray, JString};
use jni::sys::{jboolean, jfloat, jfloatArray, jint, jintArray, jlong, jstring};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::Arc;

/// Both keep what they refer to alive. The order matters: the first field is dropped first.
struct OpenWorld {
    world: World<'static>,
    surface: World<'static>,
    glimpse: World<'static>,
    climate: World<'static>,
    known: Known,
    known_surface: Known,
    generator: Arc<Generator>,
}

/// Heights that were already looked up in this world. Moving a drawing around asks for many places again.
struct Known {
    turn: u32,
    heights: Vec<(u32, i32, i32, i32)>,
    /// The columns that are probably needed next, and in which turn that was said.
    groups: [(u32, [i32; LANES], [i32; LANES]); GROUPS],
}

const GROUPS: usize = 3;

impl Known {
    const BITS: u32 = 10;

    fn new() -> Self {
        Self { turn: 0, heights: vec![(0, 0, 0, 0); 1 << Self::BITS], groups: [(0, [0; LANES], [0; LANES]); GROUPS] }
    }

    /// Forgets everything, because this is another world.
    fn open(&mut self) {
        self.turn = self.turn.wrapping_add(1);

        if self.turn == 0 {
            *self = Self { turn: 1, ..Self::new() };
        }
    }

    fn prepare(&mut self, generator: &Generator, world: &mut World, group: usize, x: &[i32; LANES], z: &[i32; LANES]) {
        self.groups[group] = (self.turn, *x, *z);
        generator.prepare(world, group, x, z);
    }

    fn height(&mut self, generator: &Generator, world: &mut World, x: i32, z: i32) -> i32 {
        let hash = (x as u32).wrapping_mul(0x9E37_79B1) ^ (z as u32).wrapping_mul(0x85EB_CA77);
        let slot = (hash.wrapping_mul(0xC2B2_AE3D) >> (32 - Self::BITS)) as usize;

        if let (turn, known_x, known_z, height) = self.heights[slot] && (turn, known_x, known_z) == (self.turn, x, z) {
            return height;
        }

        let prepared = self.groups.iter().enumerate().filter(|(_, group)| group.0 == self.turn)
            .find_map(|(number, (_, all_x, all_z))| (0..LANES).find(|&lane| (all_x[lane], all_z[lane]) == (x, z)).map(|lane| (number, lane)));
        let height = match prepared {
            Some((group, lane)) => generator.prepared_height(world, group, lane),
            None => generator.height(world, x, z),
        };
        self.heights[slot] = (self.turn, x, z, height);
        height
    }
}

struct OpenScout {
    scout: Scout<'static>,
    sketch: Arc<Sketch>,
    generator: Arc<Generator>,
    /// The pictures for all sieves, as soon as there are programs for them.
    pictures: Vec<Vec<Table>>,
}

/// Turns errors and bugs into Java exceptions, because the game must never crash.
fn guard<T: Default>(env: &mut JNIEnv, action: impl FnOnce(&mut JNIEnv) -> Result<T, String>) -> T {
    let result = catch_unwind(AssertUnwindSafe(|| action(env))).unwrap_or_else(|_| Err("a bug in the native search".into()));
    result.unwrap_or_else(|message| {
        if !env.exception_check().unwrap_or(true) {
            let _ = env.throw_new("java/lang/IllegalStateException", message);
        }

        T::default()
    })
}

/// A Java object, which is null after an error.
struct Pointer(jni::sys::jobject);

impl Default for Pointer {
    fn default() -> Self {
        Self(std::ptr::null_mut())
    }
}

fn text(error: jni::errors::Error) -> String {
    error.to_string()
}

fn give<T>(value: T) -> jlong {
    Box::into_raw(Box::new(value)) as jlong
}

/// # Safety
/// The handle has to be of the right kind, and nothing else may use it at the same time.
unsafe fn borrow<'a, T>(handle: jlong) -> &'a mut T {
    unsafe { &mut *(handle as *mut T) }
}

/// Makes a reference that lives as long as the `Arc` next to it.
fn extend<T>(owner: &Arc<T>) -> &'static T {
    unsafe { &*Arc::as_ptr(owner) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_openGenerator(mut env: JNIEnv, _: JClass, json: JString) -> jlong {
    guard(&mut env, |env| {
        let json: String = env.get_string(&json).map_err(text)?.into();
        Generator::new(&json).map(|generator| give(Arc::new(generator)))
    })
}

/// How many blocks estimates are off, or -1 when there are none.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_estimateError(_: JNIEnv, _: JClass, generator: jlong) -> jint {
    let generator: &mut Arc<Generator> = unsafe { borrow(generator) };
    if generator.can_estimate() { generator.error } else { -1 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_closeGenerator(_: JNIEnv, _: JClass, generator: jlong) {
    drop(unsafe { Box::from_raw(generator as *mut Arc<Generator>) });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_openWorld(mut env: JNIEnv, _: JClass, generator: jlong) -> jlong {
    guard(&mut env, |_| {
        let generator: Arc<Generator> = unsafe { borrow::<Arc<Generator>>(generator) }.clone();
        Ok(give(OpenWorld { world: World::new(&extend(&generator).program), surface: World::new(&extend(&generator).surface), glimpse: World::new(&extend(&generator).glimpse), climate: World::new(&extend(&generator).climate), known: Known::new(), known_surface: Known::new(), generator }))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_setSeed(_: JNIEnv, _: JClass, world: jlong, seed: jlong) {
    let open: &mut OpenWorld = unsafe { borrow(world) };
    open.world.open(seed);
    open.surface.open(seed);
    open.glimpse.open(seed);
    open.climate.open(seed);
    open.known.open();
    open.known_surface.open();
}

/// Says which heights are probably needed next: first all places from west to east, then from north to south.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_prepare(mut env: JNIEnv, _: JClass, world: jlong, surface: jboolean, group: jint, places: JIntArray) {
    guard(&mut env, |env| {
        let open: &mut OpenWorld = unsafe { borrow(world) };
        let mut both = [0; LANES * 2];
        env.get_int_array_region(&places, 0, &mut both).map_err(text)?;
        let (x, z) = (std::array::from_fn(|lane| both[lane]), std::array::from_fn(|lane| both[LANES + lane]));
        let (known, world) = if surface != 0 { (&mut open.known_surface, &mut open.surface) } else { (&mut open.known, &mut open.world) };
        known.prepare(&open.generator, world, (group as usize).min(GROUPS - 1), &x, &z);
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_height(mut env: JNIEnv, _: JClass, world: jlong, x: jint, z: jint) -> jint {
    guard(&mut env, |_| {
        let open: &mut OpenWorld = unsafe { borrow(world) };
        Ok(open.known.height(&open.generator, &mut open.world, x, z))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_hasSurface(_: JNIEnv, _: JClass, generator: jlong) -> jboolean {
    let generator: &mut Arc<Generator> = unsafe { borrow(generator) };
    jboolean::from(!generator.surface.nodes.is_empty())
}

/// The height without what only matters below the ground.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_surface(mut env: JNIEnv, _: JClass, world: jlong, x: jint, z: jint) -> jint {
    guard(&mut env, |_| {
        let open: &mut OpenWorld = unsafe { borrow(world) };
        Ok(open.known_surface.height(&open.generator, &mut open.surface, x, z))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_hasClimate(_: JNIEnv, _: JClass, generator: jlong) -> jboolean {
    let generator: &mut Arc<Generator> = unsafe { borrow(generator) };
    jboolean::from(!generator.climate_roots.is_empty())
}

/// Writes down the six numbers that biomes follow from.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_climate(mut env: JNIEnv, _: JClass, world: jlong, x: jint, y: jint, z: jint, values: JFloatArray) {
    guard(&mut env, |env| {
        let open: &mut OpenWorld = unsafe { borrow(world) };

        open.climate.go_to(&[x; LANES], y, &[z; LANES]);
        let found: Vec<f32> = open.generator.climate_roots.iter().map(|&root| open.climate.get(root)[0]).collect();
        env.set_float_array_region(&values, 0, &found).map_err(text)
    })
}

/// Only for generators that have estimates.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_estimate(mut env: JNIEnv, _: JClass, world: jlong, x: jint, z: jint) -> jint {
    guard(&mut env, |_| {
        let open: &mut OpenWorld = unsafe { borrow(world) };
        Ok(open.generator.estimates(&mut open.glimpse, &[x; LANES], &[z; LANES])[0])
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_closeWorld(_: JNIEnv, _: JClass, world: jlong) {
    drop(unsafe { Box::from_raw(world as *mut OpenWorld) });
}

const WHOLES: usize = 13;
const PARTS: usize = 2;

/// `layout` is the origin, the columns, the rows and the step. Every probe has thirteen whole numbers and two others.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_openScout(mut env: JNIEnv, _: JClass, generator: jlong, layout: JIntArray, wholes: JIntArray, parts: JFloatArray) -> jlong {
    guard(&mut env, |env| {
        let ints = |env: &mut JNIEnv, array: &JIntArray| {
            let mut values = vec![0; env.get_array_length(array).map_err(text)? as usize];
            env.get_int_array_region(array, 0, &mut values).map_err(text)?;
            Ok::<_, String>(values)
        };
        let layout = ints(env, &layout)?;
        let wholes = ints(env, &wholes)?;
        let mut numbers = vec![0.0; env.get_array_length(&parts).map_err(text)? as usize];
        env.get_float_array_region(&parts, 0, &mut numbers).map_err(text)?;
        let &[origin_x, origin_z, columns, rows, step] = layout.as_slice() else { return Err("the layout is wrong".into()) };
        let probes = wholes.chunks_exact(WHOLES).zip(numbers.chunks_exact(PARTS)).map(|(whole, part)| Probe {
            kind: match whole[0] {
                0 => Kind::Land,
                1 => Kind::Sea,
                2 => Kind::Mountains,
                3 => Kind::Canyon,
                4 => Kind::River,
                _ => Kind::Other,
            },
            middle: whole[1],
            left: whole[2],
            right: whole[3],
            height: whole[4],
            height_off: whole[5],
            required: whole[6] != 0,
            places: [(whole[7], whole[8]), (whole[9], whole[10]), (whole[11], whole[12])],
            depth: part[0],
            weight: part[1],
        }).collect();
        let sketch = Sketch { origin_x, origin_z, columns, rows, step, probes };

        if !sketch.is_valid() {
            return Err("the drawing does not fit on its grid".into());
        }

        let sketch = Arc::new(sketch);
        let generator: Arc<Generator> = unsafe { borrow::<Arc<Generator>>(generator) }.clone();
        Ok(give(OpenScout { scout: Scout::new(extend(&generator), extend(&sketch)), sketch, generator, pictures: Vec::new() }))
    })
}

/// Looks at `count` seeds and writes down three numbers for every promising one: the seed, the move, and the score.
#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_look(mut env: JNIEnv, _: JClass, scout: jlong, start: jlong, count: jint, needed: jfloat, lenient: jboolean, found: JLongArray) -> jint {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let mut results = Vec::new();

        for i in 0..count {
            if let Some(best) = open.scout.look(nth_seed(start, i), needed, lenient != 0) {
                results.extend([best.seed, i64::from(best.move_x) << 32 | i64::from(best.move_z as u32), i64::from(best.score.to_bits())]);
            }
        }

        env.set_long_array_region(&found, 0, &results).map_err(text)?;
        Ok(results.len() as jint / 3)
    })
}

/// Continues with a seed that the graphics card found, and writes down the same three numbers.
#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_settle(mut env: JNIEnv, _: JClass, scout: jlong, seed: jlong, x: jint, z: jint, found: JLongArray) {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let best = open.scout.settle_from(seed, x, z);
        let result = [best.seed, i64::from(best.move_x) << 32 | i64::from(best.move_z as u32), i64::from(best.score.to_bits())];
        env.set_long_array_region(&found, 0, &result).map_err(text)
    })
}

/// The score at one place, to compare it with what the graphics card says.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_score(mut env: JNIEnv, _: JClass, scout: jlong, seed: jlong, x: jint, z: jint) -> jfloat {
    guard(&mut env, |_| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        Ok(open.scout.score_on_grid(seed, x / open.sketch.step, z / open.sketch.step))
    })
}

/// Everything for the graphics card: how many octaves there are, how many numbers a seed needs, the two programs for the graphics card, and the numbers for each, with a line of dashes in between. After those come the same for all sieves, or "none".
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_shaders(mut env: JNIEnv, _: JClass, scout: jlong) -> jstring {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let shaders = crate::gpu::write(&open.generator, &open.sketch)?;
        let list = |words: &mut dyn Iterator<Item = u32>| words.map(|word| (word as i32).to_string()).collect::<Vec<_>>().join(" ");
        let all = [shaders.octaves.to_string(), shaders.words.to_string(), shaders.shuffle, shaders.look, list(&mut shaders.names.iter().copied()),
            list(&mut shaders.numbers.iter().map(|number| number.to_bits()))].join("\n----\n");
        let mut pictures = Vec::new();
        let mut sieve = |sieve: Option<crate::gpu::Sieve>| match sieve {
            Some(sieve) => {
                pictures.push(sieve.tables);
                [String::new(), sieve.octaves.to_string(), sieve.words.to_string(), sieve.shuffle, sieve.sift,
                list(&mut sieve.names.iter().copied()), list(&mut sieve.numbers.iter().map(|number| number.to_bits()))].join("\n----\n")
            }
            None => {
                pictures.push(Vec::new());
                "\n----\nnone".into()
            }
        };
        let all_sieves = sieve(shaders.sieve) + &sieve(shaders.fine) + &sieve(shaders.exact);
        open.pictures = pictures;
        env.new_string(all + &all_sieves).map(|string| Pointer(string.into_raw())).map_err(text)
    }).0
}

/// The drawing for the graphics card.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_sketchWords(mut env: JNIEnv, _: JClass, scout: jlong) -> jintArray {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let words: Vec<jint> = open.sketch.words().iter().map(|&word| word as jint).collect();
        let array = env.new_int_array(words.len() as jint).map_err(text)?;
        env.set_int_array_region(&array, 0, &words).map_err(text)?;
        Ok(Pointer(array.into_raw()))
    }).0
}

/// How a sieve looks at the ground: the columns and rows of its lattice, the block of the first cell, and how far the cells are apart. After that
/// come four numbers for each of its pictures: which kind it is, and the size. The sieves are numbered from the roughest one.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_sieveWords(mut env: JNIEnv, _: JClass, scout: jlong, sieve: jint) -> jintArray {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let &(every_cell, cells) = [(SIEVE_STEP, SIEVE_CELLS), (FINE_STEP, FINE_CELLS), (EXACT_STEP, EXACT_CELLS)].get(sieve as usize).ok_or("there is no such sieve")?;
        let lattice = open.sketch.lattice(every_cell, cells).ok_or("the drawing is too large")?;
        let mut words = vec![lattice.columns, lattice.rows, lattice.origin_x, lattice.origin_z, lattice.step];
        words.extend(open.pictures.get(sieve as usize).into_iter().flatten().flat_map(|table| [table.kind as i32, table.size[0] as i32, table.size[1] as i32, table.size[2] as i32]));
        let array = env.new_int_array(words.len() as jint).map_err(text)?;
        env.set_int_array_region(&array, 0, &words).map_err(text)?;
        Ok(Pointer(array.into_raw()))
    }).0
}

/// The numbers of a picture, four for every point.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_picture(mut env: JNIEnv, _: JClass, scout: jlong, sieve: jint, picture: jint) -> jfloatArray {
    guard(&mut env, |env| {
        let open: &mut OpenScout = unsafe { borrow(scout) };
        let table = open.pictures.get(sieve as usize).and_then(|list| list.get(picture as usize)).ok_or("there is no such picture")?;
        let array = env.new_float_array(table.numbers.len() as jint).map_err(text)?;
        env.set_float_array_region(&array, 0, &table.numbers).map_err(text)?;
        Ok(Pointer(array.into_raw()))
    }).0
}

/// Fills the first array with seeds, and the second one with what the graphics card needs: four numbers for each, and after
/// those the two halves of every seed.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_seeds(mut env: JNIEnv, _: JClass, start: jlong, seeds: JLongArray, words: JIntArray) {
    guard(&mut env, |env| {
        let count = env.get_array_length(&seeds).map_err(text)?;
        let all: Vec<i64> = (0..count).map(|i| nth_seed(start, i)).collect();
        let own = all.iter().flat_map(|&seed| [seed as u32, (seed as u64 >> 32) as u32]);
        let numbers: Vec<jint> = all.iter().flat_map(|&seed| Positions::of_seed(seed).words()).chain(own).map(|word| word as jint).collect();
        env.set_long_array_region(&seeds, 0, &all).map_err(text)?;
        env.set_int_array_region(&words, 0, &numbers).map_err(text)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_clonnix_terrasketch_core_fast_Native_closeScout(_: JNIEnv, _: JClass, scout: jlong) {
    drop(unsafe { Box::from_raw(scout as *mut OpenScout) });
}
