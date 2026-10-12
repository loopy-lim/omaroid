use loopy_wayland::pixels::{Layout, PixelError};

#[test]
fn padded_rows_and_pool_offset_copy_argb_channels() {
    let layout = Layout::checked(4, 2, 2, 12, 0, 24).unwrap();
    let source = [
        9, 9, 9, 9, 3, 2, 1, 128, 6, 5, 4, 255, 9, 9, 9, 9, 30, 20, 10, 64, 60, 50, 40, 32,
    ];
    let mut destination = [77; 24];
    layout
        .copy_rgba(&source, &mut destination, 2, 2, 12)
        .unwrap();
    assert_eq!(
        destination,
        [
            1, 2, 3, 128, 4, 5, 6, 255, 77, 77, 77, 77, 10, 20, 30, 64, 40, 50, 60, 32, 77, 77, 77,
            77
        ]
    );
}
#[test]
fn xrgb_is_opaque_and_copy_is_clipped_to_output() {
    let layout = Layout::checked(0, 2, 1, 8, 1, 8).unwrap();
    let mut destination = [0; 4];
    layout
        .copy_rgba(&[3, 2, 1, 0, 6, 5, 4, 2], &mut destination, 1, 1, 4)
        .unwrap();
    assert_eq!(destination, [1, 2, 3, 255]);
}
#[test]
fn rejects_negative_offset_and_dimensions() {
    assert_eq!(
        Layout::checked(-1, 1, 1, 4, 0, 4).unwrap_err(),
        PixelError::InvalidDimensions
    );
    assert_eq!(
        Layout::checked(0, 0, 1, 4, 0, 4).unwrap_err(),
        PixelError::InvalidDimensions
    );
    assert_eq!(
        Layout::checked(0, 1, -1, 4, 0, 4).unwrap_err(),
        PixelError::InvalidDimensions
    );
}
#[test]
fn rejects_undersized_stride_truncated_pool_and_large_extents() {
    assert_eq!(
        Layout::checked(0, 2, 1, 4, 0, 8).unwrap_err(),
        PixelError::InvalidStride
    );
    assert_eq!(
        Layout::checked(4, 1, 2, 4, 0, 11).unwrap_err(),
        PixelError::OutOfBounds
    );
    assert_eq!(
        Layout::checked(i32::MAX, i32::MAX, i32::MAX, i32::MAX, 0, 64).unwrap_err(),
        PixelError::InvalidStride
    );
}
#[test]
fn rejects_unsupported_format_and_truncated_source_or_destination() {
    assert_eq!(
        Layout::checked(0, 1, 1, 4, 99, 4).unwrap_err(),
        PixelError::UnsupportedFormat
    );
    let layout = Layout::checked(0, 1, 1, 4, 0, 4).unwrap();
    assert_eq!(
        layout.copy_rgba(&[0; 3], &mut [0; 4], 1, 1, 4),
        Err(PixelError::OutOfBounds)
    );
    assert_eq!(
        layout.copy_rgba(&[0; 4], &mut [0; 3], 1, 1, 4),
        Err(PixelError::OutOfBounds)
    );
}
