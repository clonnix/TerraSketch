//! The part of TerraSketch that has to be fast. It reads the terrain formulas of the game, calculates exactly the same
//! terrain, and looks at a lot of seeds with that. Everything it finds is checked by the game's own code afterwards.

mod bridge;
pub mod cells;
pub mod fast;
pub mod gpu;
mod kernel;
pub mod noise;
pub mod program;
pub mod random;
pub mod search;
mod sift;
mod tables;
pub mod terrain;
pub mod world;
