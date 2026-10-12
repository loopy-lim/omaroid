use crate::{output::extent, pixels::Layout};
use std::{io, sync::Arc};

/// Immutable, bounded SHM snapshots in back-to-front order; coordinates are top-left pixels.
#[derive(Clone)]
pub struct Layer {
    pub layout: Layout,
    pub bytes: Arc<[u8]>,
    pub x: i32,
    pub y: i32,
}
impl Layer {
    pub fn validate(&self) -> io::Result<()> {
        if self.layout.end().unwrap_or(usize::MAX) > self.bytes.len()
            || self.bytes.len() > crate::shm::MAX_FRAME
        {
            return Err(io::Error::other("invalid scene snapshot"));
        }
        Ok(())
    }
}

/// CPU fallback uses the same premultiplied BGRA contract as the GLES shader.
pub fn compose(width: i32, height: i32, layers: &[Layer]) -> io::Result<Vec<u8>> {
    let mut canvas = vec![0; extent(width, height)?];
    for layer in layers {
        layer.validate()?;
        let layout = &layer.layout;
        for sy in 0..layout.height {
            let dy = layer.y as i64 + sy as i64;
            if dy < 0 || dy >= height as i64 {
                continue;
            }
            for sx in 0..layout.width {
                let dx = layer.x as i64 + sx as i64;
                if dx < 0 || dx >= width as i64 {
                    continue;
                }
                let s = layout.offset + sy * layout.stride + sx * 4;
                let d = (dy as usize * width as usize + dx as usize) * 4;
                let alpha = if layout.format == 1 {
                    255
                } else {
                    layer.bytes[s + 3]
                } as u32;
                for c in 0..3 {
                    canvas[d + c] = (layer.bytes[s + c] as u32
                        + (canvas[d + c] as u32 * (255 - alpha) + 127) / 255)
                        .min(255) as u8;
                }
                canvas[d + 3] =
                    (alpha + (canvas[d + 3] as u32 * (255 - alpha) + 127) / 255).min(255) as u8;
            }
        }
    }
    Ok(canvas)
}
