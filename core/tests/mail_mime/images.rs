use super::readable_png;

#[test]
fn leaves_images_unconverted_for_system_preview() {
    assert!(readable_png(b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR").is_none());
    assert!(readable_png(b"II*\0\x08\0\0\0").is_none());
    assert!(readable_png(&[0xff, 0x0a, 0x00, 0x01]).is_none());
}
