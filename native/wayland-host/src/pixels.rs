#[derive(Debug, PartialEq)]
pub enum PixelError {
    InvalidDimensions,
    UnsupportedFormat,
    InvalidStride,
    OutOfBounds,
}
#[derive(Clone, Debug)]
pub struct Layout {
    pub offset: usize,
    pub width: usize,
    pub height: usize,
    pub stride: usize,
    pub format: u32,
}
impl Layout {
    pub fn checked(
        offset: i32,
        width: i32,
        height: i32,
        stride: i32,
        format: u32,
        pool_len: usize,
    ) -> Result<Self, PixelError> {
        if offset < 0 || width <= 0 || height <= 0 {
            return Err(PixelError::InvalidDimensions);
        }
        if format > 1 {
            return Err(PixelError::UnsupportedFormat);
        }
        let (offset, width, height) = (offset as usize, width as usize, height as usize);
        let row = width.checked_mul(4).ok_or(PixelError::InvalidStride)?;
        if stride <= 0 || (stride as usize) < row {
            return Err(PixelError::InvalidStride);
        }
        let layout = Self {
            offset,
            width,
            height,
            stride: stride as usize,
            format,
        };
        if layout.end()? > pool_len {
            return Err(PixelError::OutOfBounds);
        }
        Ok(layout)
    }
    pub fn end(&self) -> Result<usize, PixelError> {
        self.stride
            .checked_mul(self.height - 1)
            .and_then(|n| n.checked_add(self.width * 4))
            .and_then(|n| n.checked_add(self.offset))
            .ok_or(PixelError::OutOfBounds)
    }
    pub fn copy_rgba(
        &self,
        source: &[u8],
        target: &mut [u8],
        width: usize,
        height: usize,
        stride: usize,
    ) -> Result<(), PixelError> {
        if self.end()? > source.len()
            || width.checked_mul(4).filter(|n| *n <= stride).is_none()
            || stride
                .checked_mul(height)
                .filter(|n| *n <= target.len())
                .is_none()
        {
            return Err(PixelError::OutOfBounds);
        }
        for y in 0..self.height.min(height) {
            for x in 0..self.width.min(width) {
                let s = self.offset + y * self.stride + x * 4;
                let d = y * stride + x * 4;
                target[d..d + 4].copy_from_slice(&[
                    source[s + 2],
                    source[s + 1],
                    source[s],
                    if self.format == 1 { 255 } else { source[s + 3] },
                ]);
            }
        }
        Ok(())
    }
}
