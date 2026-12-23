/// Decodes non-native raster images (previously JXL/TIFF) into PNG for inline display.
///
/// Rust-side JXL/TIFF transcoding is intentionally omitted to avoid shipping `jxl-oxide`,
/// `brotli-decompressor`, `moxcms`, `tiff`, `zune-jpeg`, and `png` in the Android `.so`.
/// Unsupported attachment formats fall back to Android's image decoder or system viewer.
pub fn readable_png(_bytes: &[u8]) -> Option<Vec<u8>> {
    None
}

#[cfg(test)]
#[path = "../../../tests/mail_mime/images.rs"]
mod tests;
