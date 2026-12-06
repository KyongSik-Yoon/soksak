//! 순수 Rust QR 코드 인코더 (ISO/IEC 18004, Byte 모드, Version 2~6, ECC Level M) 및
//! UTF-8 반블록 터미널 렌더러.

/// Version 2~6(ECC Level M)별 규격 파라미터.
#[derive(Debug, Clone, Copy)]
struct VersionSpec {
    version: u8,
    size: usize,
    total_data_codewords: usize,
    ec_per_block: usize,
    num_blocks: usize,
    /// Byte 모드 최대 입력 바이트 수: `(total_data_codewords * 8 - 4 - 8) / 8`.
    max_bytes: usize,
}

const SPECS: [VersionSpec; 5] = [
    // V2-M: 25x25, 총 44 코드워드 = 데이터 28 + ECC 16 (1블록)
    VersionSpec {
        version: 2,
        size: 25,
        total_data_codewords: 28,
        ec_per_block: 16,
        num_blocks: 1,
        max_bytes: 26,
    },
    // V3-M: 29x29, 총 70 코드워드 = 데이터 44 + ECC 26 (1블록)
    VersionSpec {
        version: 3,
        size: 29,
        total_data_codewords: 44,
        ec_per_block: 26,
        num_blocks: 1,
        max_bytes: 42,
    },
    // V4-M: 33x33, 총 100 코드워드 = 데이터 64 + ECC 36 (2블록 x (32, 18))
    VersionSpec {
        version: 4,
        size: 33,
        total_data_codewords: 64,
        ec_per_block: 18,
        num_blocks: 2,
        max_bytes: 62,
    },
    // V5-M: 37x37, 총 134 코드워드 = 데이터 86 + ECC 48 (2블록 x (43, 24))
    VersionSpec {
        version: 5,
        size: 37,
        total_data_codewords: 86,
        ec_per_block: 24,
        num_blocks: 2,
        max_bytes: 84,
    },
    // V6-M: 41x41, 총 172 코드워드 = 데이터 108 + ECC 64 (4블록 x (27, 16))
    VersionSpec {
        version: 6,
        size: 41,
        total_data_codewords: 108,
        ec_per_block: 16,
        num_blocks: 4,
        max_bytes: 106,
    },
];

/// QR 표준 콰이어트 존 폭(모듈 수).
pub const QUIET_ZONE: usize = 4;

/// 인코딩된 QR 코드 행렬.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrCode {
    version: u8,
    size: usize,
    mask: u8,
    /// `true`는 어두운 모듈(검정), `false`는 밝은 모듈(흰색).
    modules: Vec<bool>,
}

impl QrCode {
    pub fn version(&self) -> u8 {
        self.version
    }

    pub fn size(&self) -> usize {
        self.size
    }

    pub fn mask(&self) -> u8 {
        self.mask
    }

    /// `(x, y)` 위치의 모듈 색상(`true` = dark). 범위 밖은 밝은 모듈(콰이어트 존).
    pub fn get(&self, x: isize, y: isize) -> bool {
        if x < 0 || y < 0 {
            return false;
        }
        let (x, y) = (x as usize, y as usize);
        if x >= self.size || y >= self.size {
            return false;
        }
        self.modules[y * self.size + x]
    }

    /// 콰이어트 존(4모듈)을 포함해 UTF-8 반블록(`▀`, `▄`, `█`, ` `)으로 렌더링한다.
    /// 다크 배경 터미널 기준으로 밝은 모듈을 전경 블록(`█`)으로 그려 스캐너 인식률을 확보한다.
    pub fn render_utf8(&self) -> String {
        let q = QUIET_ZONE as isize;
        let mut out = String::new();
        let mut row = -q;
        while row < self.size as isize + q {
            for col in -q..(self.size as isize + q) {
                let top_dark = self.get(col, row);
                let bot_dark = if row + 1 < self.size as isize + q {
                    self.get(col, row + 1)
                } else {
                    false // 홀수 높이일 때 하단 반줄은 밝은 콰이어트 존으로 마감
                };
                // 다크 터미널: light = 전경(█), dark = 배경( )
                let ch = match (!top_dark, !bot_dark) {
                    (true, true) => '█',
                    (true, false) => '▀',
                    (false, true) => '▄',
                    (false, false) => ' ',
                };
                out.push(ch);
            }
            out.push('\n');
            row += 2;
        }
        out
    }
}

/// 페어링 URI(`soksak://pair?host=<host>:<port>&code=<code>`)를 생성한다.
pub fn pair_uri(host: &str, port: u16, code: &str) -> String {
    let formatted_host = if host.contains(':') && !host.starts_with('[') {
        format!("[{host}]")
    } else {
        host.to_string()
    };
    format!("soksak://pair?host={formatted_host}:{port}&code={code}")
}

/// 바이트 슬라이스를 Version 2~6, ECC Level M QR 코드로 인코딩한다.
pub fn encode(data: &[u8]) -> Result<QrCode, String> {
    let spec = select_version(data.len())?;
    let data_codewords = encode_byte_mode(data, spec.total_data_codewords);
    let final_codewords = add_ecc_and_interleave(&data_codewords, spec);

    let (base_modules, is_function) = build_function_patterns(spec);
    let mut unmasked = base_modules;
    place_data_bits(&mut unmasked, &is_function, spec.size, &final_codewords);

    let mut best_mask = 0u8;
    let mut best_penalty = u32::MAX;
    let mut best_modules = Vec::new();

    for mask in 0..8u8 {
        let mut candidate = unmasked.clone();
        apply_mask(&mut candidate, &is_function, spec.size, mask);
        draw_format_bits(&mut candidate, spec.size, mask);
        let penalty = compute_penalty(&candidate, spec.size);
        if penalty < best_penalty {
            best_penalty = penalty;
            best_mask = mask;
            best_modules = candidate;
        }
    }

    Ok(QrCode {
        version: spec.version,
        size: spec.size,
        mask: best_mask,
        modules: best_modules,
    })
}

fn select_version(byte_len: usize) -> Result<VersionSpec, String> {
    SPECS
        .iter()
        .copied()
        .find(|s| byte_len <= s.max_bytes)
        .ok_or_else(|| {
            format!(
                "QR 데이터가 너무 깁니다 ({byte_len}바이트, Version 6-M 최대 {}바이트)",
                SPECS.last().unwrap().max_bytes
            )
        })
}

/// Byte 모드(0100) + 8비트 길이 + 데이터 + 종결자 + 패딩 코드워드(`0xEC`, `0x11`).
fn encode_byte_mode(data: &[u8], total_data_codewords: usize) -> Vec<u8> {
    let mut bits = Vec::with_capacity(total_data_codewords * 8);
    // Mode indicator: Byte = 0100
    push_bits(&mut bits, 0b0100, 4);
    // Character count indicator (V1~V9 Byte mode = 8 bits)
    push_bits(&mut bits, data.len() as u32, 8);
    for &b in data {
        push_bits(&mut bits, b as u32, 8);
    }
    let capacity_bits = total_data_codewords * 8;
    let terminator_len = (capacity_bits - bits.len()).min(4);
    push_bits(&mut bits, 0, terminator_len);
    while !bits.len().is_multiple_of(8) {
        bits.push(false);
    }

    let mut codewords = Vec::with_capacity(total_data_codewords);
    for chunk in bits.as_chunks::<8>().0 {
        let mut byte = 0u8;
        for &bit in chunk {
            byte = (byte << 1) | u8::from(bit);
        }
        codewords.push(byte);
    }
    let mut pad = 0xECu8;
    while codewords.len() < total_data_codewords {
        codewords.push(pad);
        pad = if pad == 0xEC { 0x11 } else { 0xEC };
    }
    codewords
}

fn push_bits(out: &mut Vec<bool>, value: u32, len: usize) {
    for shift in (0..len).rev() {
        out.push(((value >> shift) & 1) != 0);
    }
}

/// GF(256) 곱셈 (원시 다항식 0x11D = x^8 + x^4 + x^3 + x^2 + 1).
fn gf_mul(mut a: u8, mut b: u8) -> u8 {
    let mut result = 0u8;
    while b != 0 {
        if (b & 1) != 0 {
            result ^= a;
        }
        let hi = a & 0x80;
        a <<= 1;
        if hi != 0 {
            a ^= 0x1D;
        }
        b >>= 1;
    }
    result
}

/// Reed-Solomon 생성 다항식 계수(최고차항 계수 1 제외, 길이 `degree`).
fn rs_generator(degree: usize) -> Vec<u8> {
    let mut poly = vec![1u8];
    let mut root = 1u8;
    for _ in 0..degree {
        let mut next = vec![0u8; poly.len() + 1];
        for (i, &c) in poly.iter().enumerate() {
            next[i] ^= c;
            next[i + 1] ^= gf_mul(c, root);
        }
        poly = next;
        root = gf_mul(root, 2);
    }
    poly[1..].to_vec()
}

/// 데이터 블록에 대한 길이 `ec_len`의 Reed-Solomon 오류 정정 코드워드 계산.
fn rs_remainder(data: &[u8], ec_len: usize) -> Vec<u8> {
    let gen = rs_generator(ec_len);
    let mut rem = vec![0u8; ec_len];
    for &b in data {
        let factor = b ^ rem[0];
        rem.rotate_left(1);
        rem[ec_len - 1] = 0;
        if factor != 0 {
            for (r, &g) in rem.iter_mut().zip(&gen) {
                *r ^= gf_mul(g, factor);
            }
        }
    }
    rem
}

fn add_ecc_and_interleave(data: &[u8], spec: VersionSpec) -> Vec<u8> {
    let block_data_len = spec.total_data_codewords / spec.num_blocks;
    let mut data_blocks = Vec::with_capacity(spec.num_blocks);
    let mut ecc_blocks = Vec::with_capacity(spec.num_blocks);

    for b in 0..spec.num_blocks {
        let slice = &data[b * block_data_len..(b + 1) * block_data_len];
        data_blocks.push(slice);
        ecc_blocks.push(rs_remainder(slice, spec.ec_per_block));
    }

    let mut out =
        Vec::with_capacity(spec.total_data_codewords + spec.num_blocks * spec.ec_per_block);
    for i in 0..block_data_len {
        for block in &data_blocks {
            out.push(block[i]);
        }
    }
    for i in 0..spec.ec_per_block {
        for block in &ecc_blocks {
            out.push(block[i]);
        }
    }
    out
}

fn set_func(
    modules: &mut [bool],
    is_func: &mut [bool],
    size: usize,
    x: usize,
    y: usize,
    dark: bool,
) {
    let idx = y * size + x;
    modules[idx] = dark;
    is_func[idx] = true;
}

/// 파인더, 구분자, 타이밍, 얼라인먼트, 다크 모듈, 포맷 정보 예약 영역을 배치한다.
fn build_function_patterns(spec: VersionSpec) -> (Vec<bool>, Vec<bool>) {
    let size = spec.size;
    let mut modules = vec![false; size * size];
    let mut is_func = vec![false; size * size];

    // 파인더 패턴 3곳 + 1모듈 구분자
    draw_finder(&mut modules, &mut is_func, size, 3, 3);
    draw_finder(&mut modules, &mut is_func, size, size - 4, 3);
    draw_finder(&mut modules, &mut is_func, size, 3, size - 4);

    // 타이밍 패턴 (row 6, col 6)
    for i in 8..(size - 8) {
        let dark = i % 2 == 0;
        set_func(&mut modules, &mut is_func, size, i, 6, dark);
        set_func(&mut modules, &mut is_func, size, 6, i, dark);
    }

    // 얼라인먼트 패턴 (Version 2~6은 모두 (size - 7, size - 7) 1개)
    let center = size - 7;
    for dy in -2isize..=2 {
        for dx in -2isize..=2 {
            let dark = dx.abs().max(dy.abs()) != 1;
            set_func(
                &mut modules,
                &mut is_func,
                size,
                (center as isize + dx) as usize,
                (center as isize + dy) as usize,
                dark,
            );
        }
    }

    // 다크 모듈: (x = 8, y = 4 * version + 9)
    let dark_y = 4 * usize::from(spec.version) + 9;
    set_func(&mut modules, &mut is_func, size, 8, dark_y, true);

    // 포맷 정보 영역 예약 (실제 비트는 마스크 선택 시 기록)
    reserve_format_areas(&mut modules, &mut is_func, size);

    (modules, is_func)
}

fn draw_finder(modules: &mut [bool], is_func: &mut [bool], size: usize, cx: usize, cy: usize) {
    for dy in -4isize..=4 {
        for dx in -4isize..=4 {
            let x = cx as isize + dx;
            let y = cy as isize + dy;
            if x < 0 || y < 0 || x >= size as isize || y >= size as isize {
                continue;
            }
            let dist = dx.abs().max(dy.abs());
            let dark = dist != 2 && dist != 4;
            set_func(modules, is_func, size, x as usize, y as usize, dark);
        }
    }
}

fn reserve_format_areas(modules: &mut [bool], is_func: &mut [bool], size: usize) {
    // 좌상단 복사본
    for i in 0..=5 {
        set_func(modules, is_func, size, i, 8, false);
        set_func(modules, is_func, size, 8, i, false);
    }
    set_func(modules, is_func, size, 7, 8, false);
    set_func(modules, is_func, size, 8, 8, false);
    set_func(modules, is_func, size, 8, 7, false);

    // 좌하단 + 우상단 복사본
    for i in 0..7 {
        set_func(modules, is_func, size, 8, size - 1 - i, false);
    }
    for i in 0..8 {
        set_func(modules, is_func, size, size - 8 + i, 8, false);
    }
}

/// 지그재그 순서로 데이터 비트를 배치한다(MSB 우선, 남는 모듈은 remainder 0비트).
fn place_data_bits(modules: &mut [bool], is_func: &[bool], size: usize, codewords: &[u8]) {
    let total_bits = codewords.len() * 8;
    let mut bit_idx = 0usize;
    let mut upward = true;
    let mut right = size as isize - 1;

    while right >= 1 {
        if right == 6 {
            right -= 1; // 타이밍 열(col 6) 건너뛰기
        }
        for step in 0..size {
            let y = if upward { size - 1 - step } else { step };
            for dx in 0..2 {
                let x = (right - dx) as usize;
                let idx = y * size + x;
                if !is_func[idx] {
                    let bit = if bit_idx < total_bits {
                        ((codewords[bit_idx / 8] >> (7 - (bit_idx % 8))) & 1) != 0
                    } else {
                        false
                    };
                    modules[idx] = bit;
                    bit_idx += 1;
                }
            }
        }
        upward = !upward;
        right -= 2;
    }
}

fn apply_mask(modules: &mut [bool], is_func: &[bool], size: usize, mask: u8) {
    for r in 0..size {
        for c in 0..size {
            let idx = r * size + c;
            if is_func[idx] {
                continue;
            }
            let invert = match mask {
                0 => (r + c).is_multiple_of(2),
                1 => r.is_multiple_of(2),
                2 => c.is_multiple_of(3),
                3 => (r + c).is_multiple_of(3),
                4 => ((r / 2) + (c / 3)).is_multiple_of(2),
                5 => ((r * c) % 2) + ((r * c) % 3) == 0,
                6 => (((r * c) % 2) + ((r * c) % 3)).is_multiple_of(2),
                7 => (((r + c) % 2) + ((r * c) % 3)).is_multiple_of(2),
                _ => false,
            };
            if invert {
                modules[idx] = !modules[idx];
            }
        }
    }
}

/// ECC Level M(`00`) + 3비트 마스크에 대한 BCH(15, 5) 포맷 정보 비트 계산.
fn format_bits_level_m(mask: u8) -> u16 {
    let data = u16::from(mask & 0b111); // Level M = 0b00 << 3
    let mut rem = data << 10;
    for i in (10..=14).rev() {
        if (rem & (1 << i)) != 0 {
            rem ^= 0x537 << (i - 10);
        }
    }
    ((data << 10) | rem) ^ 0x5412
}

fn draw_format_bits(modules: &mut [bool], size: usize, mask: u8) {
    let bits = format_bits_level_m(mask);
    let bit = |pos: u32| -> bool { ((bits >> pos) & 1) != 0 };

    // Copy 1 (좌상단): bit 14 -> (0,8) .. bit 0 -> (8,0)
    let copy1 = [
        (0, 8),
        (1, 8),
        (2, 8),
        (3, 8),
        (4, 8),
        (5, 8),
        (7, 8),
        (8, 8),
        (8, 7),
        (8, 5),
        (8, 4),
        (8, 3),
        (8, 2),
        (8, 1),
        (8, 0),
    ];
    for (i, &(x, y)) in copy1.iter().enumerate() {
        modules[y * size + x] = bit(14 - i as u32);
    }

    // Copy 2 (좌하단 bit 14..8 + 우상단 bit 7..0)
    for i in 0..7 {
        modules[(size - 1 - i) * size + 8] = bit(14 - i as u32);
    }
    for i in 0..8 {
        modules[8 * size + (size - 8 + i)] = bit(7 - i as u32);
    }
}

/// ISO/IEC 18004 마스크 페널티(N1 + N2 + N3 + N4) 계산.
fn compute_penalty(modules: &[bool], size: usize) -> u32 {
    let mut penalty = 0u32;

    // N1: 행/열에서 같은 색이 5개 이상 연속
    for r in 0..size {
        penalty += run_penalty((0..size).map(|c| modules[r * size + c]));
    }
    for c in 0..size {
        penalty += run_penalty((0..size).map(|r| modules[r * size + c]));
    }

    // N2: 2x2 동일 색 블록마다 +3
    for r in 0..(size - 1) {
        for c in 0..(size - 1) {
            let color = modules[r * size + c];
            if modules[r * size + c + 1] == color
                && modules[(r + 1) * size + c] == color
                && modules[(r + 1) * size + c + 1] == color
            {
                penalty += 3;
            }
        }
    }

    // N3: 1:1:3:1:1 파인더 유사 패턴 (10111010000 또는 00001011101)
    const PAT1: [bool; 11] = [
        true, false, true, true, true, false, true, false, false, false, false,
    ];
    const PAT2: [bool; 11] = [
        false, false, false, false, true, false, true, true, true, false, true,
    ];
    for r in 0..size {
        for c in 0..=(size - 11) {
            let slice = &modules[r * size + c..r * size + c + 11];
            if slice == PAT1 || slice == PAT2 {
                penalty += 40;
            }
        }
    }
    for c in 0..size {
        for r in 0..=(size - 11) {
            let mut match1 = true;
            let mut match2 = true;
            for k in 0..11 {
                let v = modules[(r + k) * size + c];
                if v != PAT1[k] {
                    match1 = false;
                }
                if v != PAT2[k] {
                    match2 = false;
                }
                if !match1 && !match2 {
                    break;
                }
            }
            if match1 || match2 {
                penalty += 40;
            }
        }
    }

    // N4: 전체 어두운 모듈 비율이 50%에서 5% 벗어날 때마다 +10
    let dark = modules.iter().filter(|&&m| m).count() as i64;
    let total = (size * size) as i64;
    let diff = (dark * 20 - total * 10).abs();
    let k = (diff / total) as u32;
    penalty += k * 10;

    penalty
}

fn run_penalty(mut iter: impl Iterator<Item = bool>) -> u32 {
    let Some(mut prev) = iter.next() else {
        return 0;
    };
    let mut run = 1u32;
    let mut score = 0u32;
    for cur in iter {
        if cur == prev {
            run += 1;
        } else {
            if run >= 5 {
                score += 3 + (run - 5);
            }
            prev = cur;
            run = 1;
        }
    }
    if run >= 5 {
        score += 3 + (run - 5);
    }
    score
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 다항식 평가 (GF(256)에서 x에 대한 값): RS 신드롬 검증용.
    fn gf_eval_poly(coeffs: &[u8], x: u8) -> u8 {
        let mut acc = 0u8;
        for &c in coeffs {
            acc = gf_mul(acc, x) ^ c;
        }
        acc
    }

    #[test]
    fn version_selection_boundaries() {
        assert_eq!(encode(&[b'a'; 1]).unwrap().version(), 2);
        assert_eq!(encode(&[b'a'; 26]).unwrap().version(), 2);
        assert_eq!(encode(&[b'a'; 27]).unwrap().version(), 3);
        assert_eq!(encode(&[b'a'; 42]).unwrap().version(), 3);
        assert_eq!(encode(&[b'a'; 43]).unwrap().version(), 4);
        assert_eq!(encode(&[b'a'; 62]).unwrap().version(), 4);
        assert_eq!(encode(&[b'a'; 63]).unwrap().version(), 5);
        assert_eq!(encode(&[b'a'; 84]).unwrap().version(), 5);
        assert_eq!(encode(&[b'a'; 85]).unwrap().version(), 6);
        assert_eq!(encode(&[b'a'; 106]).unwrap().version(), 6);
        assert!(encode(&[b'a'; 107]).is_err());
    }

    #[test]
    fn rs_ecc_codewords_have_zero_syndromes_for_all_versions() {
        // 생성 다항식 기본 검증 (degree 1, 2, 3)
        assert_eq!(rs_generator(1), vec![1]);
        assert_eq!(rs_generator(2), vec![3, 2]);
        assert_eq!(rs_generator(3), vec![7, 14, 8]);

        // 알려진 ISO/IEC 18004 V1-M 예제 벡터 검증 (데이터 16바이트, ECC 10바이트)
        let iso_data = [
            0x20, 0x5b, 0x0b, 0x78, 0xd1, 0x72, 0xdc, 0x4d, 0x43, 0x40, 0xec, 0x11, 0xec, 0x11,
            0xec, 0x11,
        ];
        let iso_ecc = rs_remainder(&iso_data, 10);
        assert_eq!(
            iso_ecc,
            vec![0xc4, 0x23, 0x27, 0x77, 0xeb, 0xd7, 0xe7, 0xe2, 0x5d, 0x17]
        );

        // V2~V6 모든 스펙의 블록에 대해 생성된 코드워드가 alpha^0..alpha^(ec-1)에서 신드롬 0인지 검증
        for spec in SPECS {
            let sample = vec![b'S'; spec.max_bytes];
            let data_cw = encode_byte_mode(&sample, spec.total_data_codewords);
            let block_len = spec.total_data_codewords / spec.num_blocks;
            for b in 0..spec.num_blocks {
                let block = &data_cw[b * block_len..(b + 1) * block_len];
                let ecc = rs_remainder(block, spec.ec_per_block);
                assert_eq!(ecc.len(), spec.ec_per_block);
                let mut codeword = Vec::with_capacity(block.len() + ecc.len());
                codeword.extend_from_slice(block);
                codeword.extend_from_slice(&ecc);

                let mut root = 1u8;
                for _ in 0..spec.ec_per_block {
                    assert_eq!(
                        gf_eval_poly(&codeword, root),
                        0,
                        "V{} 블록 {b} 신드롬 불일치",
                        spec.version
                    );
                    root = gf_mul(root, 2);
                }
            }
        }
    }

    #[test]
    fn format_bits_match_iso_table_c1() {
        assert_eq!(format_bits_level_m(0), 0x5412);
        assert_eq!(format_bits_level_m(1), 0x5125);
        assert_eq!(format_bits_level_m(2), 0x5E7C);
        assert_eq!(format_bits_level_m(3), 0x5B4B);
        assert_eq!(format_bits_level_m(4), 0x45F9);
        assert_eq!(format_bits_level_m(5), 0x40CE);
        assert_eq!(format_bits_level_m(6), 0x4F97);
        assert_eq!(format_bits_level_m(7), 0x4AA0);
    }

    #[test]
    fn function_patterns_and_utf8_rendering_with_quiet_zone() {
        let uri = pair_uri("100.100.1.2", 48620, "ABCDEFGH23");
        assert_eq!(uri, "soksak://pair?host=100.100.1.2:48620&code=ABCDEFGH23");
        assert_eq!(
            pair_uri("fd7a:115c:a1e0::1", 48620, "ABCDEFGH23"),
            "soksak://pair?host=[fd7a:115c:a1e0::1]:48620&code=ABCDEFGH23"
        );

        let qr = encode(uri.as_bytes()).unwrap();
        assert_eq!(qr.version(), 4);
        assert_eq!(qr.size(), 33);

        // 파인더 중심 3곳 및 다크 모듈 확인
        let s = qr.size() as isize;
        assert!(qr.get(3, 3));
        assert!(qr.get(s - 4, 3));
        assert!(qr.get(3, s - 4));
        assert!(qr.get(8, 4 * qr.version() as isize + 9));
        // 얼라인먼트 중심 확인
        assert!(qr.get(s - 7, s - 7));

        // UTF-8 반블록 렌더링 검증
        let rendered = qr.render_utf8();
        let lines: Vec<&str> = rendered.lines().collect();
        let expected_width = qr.size() + 2 * QUIET_ZONE;
        let expected_rows = (qr.size() + 2 * QUIET_ZONE).div_ceil(2);
        assert_eq!(lines.len(), expected_rows);
        for line in &lines {
            assert_eq!(line.chars().count(), expected_width);
            assert!(line.chars().all(|c| matches!(c, '▀' | '▄' | '█' | ' ')));
        }
        // 상단 콰이어트 존 2줄(4모듈)은 모두 밝은 블록('█')
        assert!(lines[0].chars().all(|c| c == '█'));
        assert!(lines[1].chars().all(|c| c == '█'));
        // 좌우 콰이어트 존 4컬럼도 모두 밝은 블록('█')
        for line in &lines {
            let chars: Vec<char> = line.chars().collect();
            assert!(chars[..QUIET_ZONE].iter().all(|&c| c == '█'));
            assert!(chars[expected_width - QUIET_ZONE..]
                .iter()
                .all(|&c| c == '█'));
        }
    }
}
