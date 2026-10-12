use loopy_wayland::selection::text_from_utf16;
#[test]
fn utf16_round_trip_preserves_emoji_korean_and_embedded_zero() {
    let expected = "복사 😺\0끝";
    let utf16: Vec<u16> = expected.encode_utf16().collect();
    let text = text_from_utf16(&utf16).unwrap();
    assert_eq!(text, expected);
    assert_eq!(text.encode_utf16().collect::<Vec<_>>(), utf16);
}
#[test]
fn limit_applies_to_utf8_bytes_without_cutting_surrogates() {
    assert_eq!(text_from_utf16(&vec![0x61; 65536]).unwrap().len(), 65536);
    assert!(text_from_utf16(&vec![0x61; 65537]).is_none());
    let emoji: Vec<u16> = "😺".repeat(16385).encode_utf16().collect();
    assert!(text_from_utf16(&emoji).is_none());
}
