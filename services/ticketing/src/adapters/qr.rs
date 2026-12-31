use qrcode::render::svg;
use qrcode::QrCode;

use crate::error::CodedError;

/// Render a ticket code as an inline SVG QR code.
pub fn render_svg(code: &str) -> Result<String, CodedError> {
    let qr = QrCode::new(code.as_bytes())
        .map_err(|_| CodedError::internal("failed to build QR code"))?;
    Ok(qr
        .render::<svg::Color>()
        .min_dimensions(180, 180)
        .dark_color(svg::Color("#111111"))
        .light_color(svg::Color("#ffffff"))
        .build())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_svg_for_ticket_code() {
        let svg = render_svg("ABCDEFGHJKLM").expect("render QR");
        assert!(svg.contains("<svg"));
        assert!(svg.contains("</svg>"));
    }
}
