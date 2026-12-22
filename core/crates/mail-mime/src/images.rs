use std::io::Cursor;

use jxl_oxide::{EnumColourEncoding, JxlImage, RenderingIntent};
use tiff::ColorType;
use tiff::decoder::{Decoder, DecodingResult, Limits};

const MAX_IMAGE_DIMENSION: u32 = 8_192;
const MAX_IMAGE_PIXELS: u64 = 16_777_216;
const MAX_DECODED_BYTES: usize = 64 * 1024 * 1024;

const JXL_CODESTREAM: &[u8] = &[0xff, 0x0a];
const JXL_CONTAINER: &[u8] = &[
    0, 0, 0, 0x0c, b'J', b'X', b'L', b' ', 0x0d, 0x0a, 0x87, 0x0a,
];

fn checked_buffer_len(width: u32, height: u32, bytes_per_pixel: usize) -> Option<usize> {
    if width == 0
        || height == 0
        || width > MAX_IMAGE_DIMENSION
        || height > MAX_IMAGE_DIMENSION
        || bytes_per_pixel == 0
    {
        return None;
    }
    let pixels = (width as u64).checked_mul(height as u64)?;
    if pixels > MAX_IMAGE_PIXELS {
        return None;
    }
    let total = usize::try_from(pixels).ok()?.checked_mul(bytes_per_pixel)?;
    (total <= MAX_DECODED_BYTES).then_some(total)
}

fn is_jxl(bytes: &[u8]) -> bool {
    bytes.starts_with(JXL_CODESTREAM) || bytes.starts_with(JXL_CONTAINER)
}

pub fn readable_png(bytes: &[u8]) -> Option<Vec<u8>> {
    png_from_jxl(bytes).or_else(|| png_from_tiff(bytes))
}

fn png_from_jxl(bytes: &[u8]) -> Option<Vec<u8>> {
    if !is_jxl(bytes) {
        return None;
    }
    let mut image = JxlImage::builder().read(bytes).ok()?;
    if image.num_loaded_keyframes() == 0 {
        return None;
    }
    checked_buffer_len(image.width(), image.height(), 4)?;
    image.request_color_encoding(EnumColourEncoding::srgb(RenderingIntent::Relative));
    let render = image.render_frame(0).ok()?;
    let mut stream = render.stream();
    let (width, height, channels) = (stream.width(), stream.height(), stream.channels());
    let buffer_len = checked_buffer_len(width, height, usize::try_from(channels).ok()?)?;
    let mut pixels = vec![0u8; buffer_len];
    stream.write_to_buffer(&mut pixels);
    encode_png(
        width,
        height,
        color_type(channels)?,
        png::BitDepth::Eight,
        &pixels,
    )
}

fn png_from_tiff(bytes: &[u8]) -> Option<Vec<u8>> {
    let mut limits = Limits::default();
    limits.decoding_buffer_size = MAX_DECODED_BYTES;
    limits.intermediate_buffer_size = MAX_DECODED_BYTES;
    limits.ifd_value_size = 1024 * 1024;
    let mut decoder = Decoder::new(Cursor::new(bytes)).ok()?.with_limits(limits);
    let (width, height) = decoder.dimensions().ok()?;
    let (channels, depth) = match decoder.colortype().ok()? {
        ColorType::Gray(depth) => (1, depth),
        ColorType::Multiband {
            bit_depth,
            num_samples: 2,
        } => (2, bit_depth),
        ColorType::RGB(depth) => (3, depth),
        ColorType::RGBA(depth) => (4, depth),
        _ => return None,
    };
    let bytes_per_sample = match depth {
        1 | 8 => 1,
        16 => 2,
        _ => return None,
    };
    let bytes_per_pixel = usize::try_from(channels)
        .ok()?
        .checked_mul(bytes_per_sample)?;
    checked_buffer_len(width, height, bytes_per_pixel)?;
    let (depth, pixels) = match (depth, decoder.read_image().ok()?) {
        (1, DecodingResult::U8(pixels)) => (png::BitDepth::One, pixels),
        (8, DecodingResult::U8(pixels)) => (png::BitDepth::Eight, pixels),
        (16, DecodingResult::U16(pixels)) => (
            png::BitDepth::Sixteen,
            pixels
                .iter()
                .flat_map(|sample| sample.to_be_bytes())
                .collect(),
        ),
        _ => return None,
    };
    if depth == png::BitDepth::One && channels != 1 {
        return None;
    }
    encode_png(width, height, color_type(channels)?, depth, &pixels)
}

fn color_type(channels: u32) -> Option<png::ColorType> {
    match channels {
        1 => Some(png::ColorType::Grayscale),
        2 => Some(png::ColorType::GrayscaleAlpha),
        3 => Some(png::ColorType::Rgb),
        4 => Some(png::ColorType::Rgba),
        _ => None,
    }
}

fn encode_png(
    width: u32,
    height: u32,
    color: png::ColorType,
    depth: png::BitDepth,
    pixels: &[u8],
) -> Option<Vec<u8>> {
    let mut encoded = Vec::new();
    let mut encoder = png::Encoder::new(&mut encoded, width, height);
    encoder.set_color(color);
    encoder.set_depth(depth);
    encoder.write_header().ok()?.write_image_data(pixels).ok()?;
    Some(encoded)
}

#[cfg(test)]
#[path = "../../../tests/mail_mime/images.rs"]
mod tests;

#[cfg(test)]
mod regression_tests {
    use super::*;

    #[test]
    fn checked_buffer_len_rejects_oversized_and_overflowing_dimensions() {
        assert_eq!(checked_buffer_len(0, 100, 4), None);
        assert_eq!(checked_buffer_len(100, 0, 4), None);
        assert_eq!(checked_buffer_len(MAX_IMAGE_DIMENSION + 1, 1, 4), None);
        assert_eq!(checked_buffer_len(1, MAX_IMAGE_DIMENSION + 1, 4), None);
        assert_eq!(checked_buffer_len(u32::MAX, u32::MAX, 4), None);
        // 8192 x 8192 = 67M pixels > MAX_IMAGE_PIXELS (16M)
        assert_eq!(checked_buffer_len(8_192, 8_192, 4), None);
        // 4096 x 4096 x 4 = 64 MiB (allowed)
        assert_eq!(checked_buffer_len(4_096, 4_096, 4), Some(64 * 1024 * 1024));
        // 4096 x 4096 x 8 = 128 MiB > MAX_DECODED_BYTES (rejected)
        assert_eq!(checked_buffer_len(4_096, 4_096, 8), None);
    }
}
