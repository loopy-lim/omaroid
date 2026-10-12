use loopy_wayland::{
    pixels::Layout,
    shm::{Buffer, Pool},
};
use std::{
    fs::{File, OpenOptions},
    io::Write,
    os::unix::fs::FileExt,
    sync::atomic::{AtomicU64, Ordering},
};
static SEQ: AtomicU64 = AtomicU64::new(0);
fn file(data: &[u8]) -> File {
    let path = std::env::temp_dir().join(format!(
        "loopy-shm-{}-{}",
        std::process::id(),
        SEQ.fetch_add(1, Ordering::Relaxed)
    ));
    let mut f = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&path)
        .unwrap();
    std::fs::remove_file(path).unwrap();
    f.write_all(data).unwrap();
    f
}
#[test]
fn snapshot_preserves_valid_pixels_with_nonzero_offset() {
    let pool = Pool::new(file(&[0, 0, 0, 0, 3, 2, 1, 255]), 8).unwrap();
    let buffer = Buffer {
        pool,
        layout: Layout::checked(4, 1, 1, 4, 0, 8).unwrap(),
    };
    assert_eq!(buffer.snapshot().unwrap(), [3, 2, 1, 255]);
}
#[test]
fn foot_sparse_pool_reads_only_its_buffer_at_a_large_offset() {
    let f = file(&[]);
    f.set_len(512 * 1024 * 1024).unwrap();
    let offset = 128 * 1024 * 1024;
    f.write_all_at(&[3, 2, 1, 255], offset as u64).unwrap();
    let pool = Pool::new(f, 512 * 1024 * 1024).unwrap();
    let buffer = Buffer {
        pool,
        layout: Layout::checked(offset, 1920, 975, 7680, 1, 512 * 1024 * 1024).unwrap(),
    };
    let data = buffer.snapshot().unwrap();
    assert_eq!(data.len(), 1920 * 975 * 4);
    assert_eq!(&data[..4], &[3, 2, 1, 255]);
}
#[test]
fn truncated_pool_returns_error_instead_of_accessing_stale_memory() {
    let pool = Pool::new(file(&[0; 16]), 16).unwrap();
    let buffer = Buffer {
        pool: pool.clone(),
        layout: Layout::checked(0, 2, 2, 8, 0, 16).unwrap(),
    };
    pool.file.set_len(4).unwrap();
    assert!(buffer.snapshot().is_err());
}
#[test]
fn pool_cannot_claim_missing_bytes_or_shrink_existing_buffers() {
    assert!(Pool::new(file(&[0; 8]), 16).is_err());
    let pool = Pool::new(file(&[0; 16]), 8).unwrap();
    assert!(pool.resize(4).is_err());
    assert!(pool.resize(17).is_err());
    pool.resize(16).unwrap();
    assert_eq!(*pool.size.lock().unwrap(), 16);
}
