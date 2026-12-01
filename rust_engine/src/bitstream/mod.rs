//! Bitstream utilities: Annex-B ↔ AVCC, parameter set handling, simple analysis.

/// Convert length-prefixed (AVCC) to Annex-B (start codes)
pub fn avcc_to_annexb(data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(data.len() + 32);
    let mut i = 0;
    while i + 4 <= data.len() {
        let len = u32::from_be_bytes([data[i], data[i+1], data[i+2], data[i+3]]) as usize;
        i += 4;
        if i + len > data.len() {
            break;
        }
        out.extend_from_slice(&[0, 0, 0, 1]);
        out.extend_from_slice(&data[i..i+len]);
        i += len;
    }
    out
}

/// Very simple H.264 NAL type check (for keyframe detection)
pub fn is_h264_keyframe(annexb: &[u8]) -> bool {
    let mut i = 0;
    while i + 4 < annexb.len() {
        // find start code
        if annexb[i] == 0 && annexb[i+1] == 0 && (annexb[i+2] == 1 || (annexb[i+2] == 0 && annexb[i+3] == 1)) {
            let nal_start = if annexb[i+2] == 1 { i + 3 } else { i + 4 };
            if nal_start < annexb.len() {
                let nal_type = annexb[nal_start] & 0x1F;
                // IDR = 5
                if nal_type == 5 {
                    return true;
                }
            }
            i = nal_start;
        } else {
            i += 1;
        }
    }
    false
}