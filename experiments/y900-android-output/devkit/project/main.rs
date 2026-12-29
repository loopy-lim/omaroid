use std::io::{self, Read};

extern "C" {
    fn total_us(samples: *const u32, count: usize) -> u64;
    fn late_frames(samples: *const u32, count: usize, budget: u32) -> usize;
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let budget = std::env::args().nth(1).ok_or("expected budget in us")?.parse()?;
    let mut input = String::new();
    io::stdin().read_to_string(&mut input)?;
    let samples = input.split_whitespace().map(str::parse).collect::<Result<Vec<u32>, _>>()?;
    let count = samples.len();
    let total = unsafe { total_us(samples.as_ptr(), count) };
    let late = unsafe { late_frames(samples.as_ptr(), count, budget) };
    println!("{count} {total} {late}");
    Ok(())
}
