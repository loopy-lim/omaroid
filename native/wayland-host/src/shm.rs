use crate::pixels::Layout;
use std::{
    fs::File,
    io,
    os::unix::fs::FileExt,
    sync::{Arc, Mutex},
};

pub const MAX_POOL: usize = 1024 * 1024 * 1024;
pub const MAX_FRAME: usize = 64 * 1024 * 1024;
pub struct Pool {
    pub file: File,
    pub size: Mutex<usize>,
}
pub struct Buffer {
    pub pool: Arc<Pool>,
    pub layout: Layout,
}
impl Pool {
    pub fn new(file: File, size: i32) -> io::Result<Arc<Self>> {
        if size <= 0 || size as usize > MAX_POOL || file.metadata()?.len() < size as u64 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid shm pool extent",
            ));
        }
        Ok(Arc::new(Self {
            file,
            size: Mutex::new(size as usize),
        }))
    }
    pub fn resize(&self, size: i32) -> io::Result<()> {
        let mut current = self.size.lock().unwrap();
        if size <= 0
            || (size as usize) < *current
            || size as usize > MAX_POOL
            || self.file.metadata()?.len() < size as u64
        {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid shm pool resize",
            ));
        }
        *current = size as usize;
        Ok(())
    }
}
impl Buffer {
    pub fn pixel_layout(&self) -> Layout {
        let mut layout = self.layout.clone();
        layout.offset = 0;
        layout
    }
    pub fn snapshot(&self) -> io::Result<Vec<u8>> {
        let end = self
            .layout
            .end()
            .map_err(|_| io::Error::other("invalid buffer extent"))?;
        if end > *self.pool.size.lock().unwrap() || self.pool.file.metadata()?.len() < end as u64 {
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "shm pool was truncated",
            ));
        }
        let size = end - self.layout.offset;
        if size > MAX_FRAME {
            return Err(io::Error::other("buffer pixels exceed 64MiB"));
        }
        let mut data = vec![0; size];
        self.pool
            .file
            .read_exact_at(&mut data, self.layout.offset as u64)?;
        Ok(data)
    }
}
