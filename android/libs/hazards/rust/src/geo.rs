//! Pure geometry, no JNI: unit-testable on the host.

const M_PER_DEG_LAT: f64 = 111_132.0;
const M_PER_DEG_LON_EQ: f64 = 111_320.0;
/// Segments per pruning chunk.
pub const CHUNK: usize = 16;

/// `Math.toRadians` / `Math.toDegrees` as current Android computes them (one multiplication by
/// these constants), so bearings match the Kotlin code to the last bit there.
const DEG_TO_RAD: f64 = 0.017453292519943295;
const RAD_TO_DEG: f64 = 57.29577951308232;

#[inline]
fn to_rad(deg: f64) -> f64 {
    deg * DEG_TO_RAD
}

#[inline]
fn to_deg(rad: f64) -> f64 {
    rad * RAD_TO_DEG
}

/// Distance from the origin to segment A-B (local planar metres). Mirrors the Kotlin code.
#[inline]
fn point_segment_distance(ax: f64, ay: f64, bx: f64, by: f64) -> f64 {
    let dx = bx - ax;
    let dy = by - ay;
    let len2 = dx * dx + dy * dy;
    if len2 <= 1e-9 {
        return ax.hypot(ay);
    }
    let t = ((-ax * dx - ay * dy) / len2).clamp(0.0, 1.0);
    (ax + t * dx).hypot(ay + t * dy)
}

/// Initial great-circle bearing from point 1 to point 2, degrees 0..360.
pub fn initial_bearing_deg(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let p1 = to_rad(lat1);
    let p2 = to_rad(lat2);
    let dl = to_rad(lon2 - lon1);
    let y = dl.sin() * p2.cos();
    let x = p1.cos() * p2.sin() - p1.sin() * p2.cos() * dl.cos();
    (to_deg(y.atan2(x)) + 360.0) % 360.0
}

/// Projection of one hazard: scale factors for the local east/north frame.
struct Frame {
    lat: f64,
    lon: f64,
    m_lon: f64,
}

impl Frame {
    fn new(lat: f64, lon: f64) -> Self {
        Frame { lat, lon, m_lon: M_PER_DEG_LON_EQ * to_rad(lat).cos() }
    }

    #[inline]
    fn seg_dist(&self, r: &[f64], i: usize) -> f64 {
        let ax = (r[i + 1] - self.lon) * self.m_lon;
        let ay = (r[i] - self.lat) * M_PER_DEG_LAT;
        let bx = (r[i + 3] - self.lon) * self.m_lon;
        let by = (r[i + 2] - self.lat) * M_PER_DEG_LAT;
        point_segment_distance(ax, ay, bx, by)
    }

    /// Writes (distance, bearing, lateral) for the segment starting at flat index `i`. When no
    /// segment gave a comparable distance (NaN coordinates; Kotlin returns null there) the
    /// distance is NaN.
    fn finish(&self, r: &[f64], i: usize, dist: f64, out: &mut [f64]) {
        if dist == f64::MAX {
            out.copy_from_slice(&[f64::NAN, 0.0, 0.0]);
            return;
        }
        let ax = (r[i + 1] - self.lon) * self.m_lon;
        let ay = (r[i] - self.lat) * M_PER_DEG_LAT;
        let bx = (r[i + 3] - self.lon) * self.m_lon;
        let by = (r[i + 2] - self.lat) * M_PER_DEG_LAT;
        let dx = bx - ax;
        let dy = by - ay;
        let len = dx.hypot(dy);
        let lateral = if len <= 1e-9 { 0.0 } else { (dy * ax - dx * ay) / len };
        out[0] = dist;
        out[1] = initial_bearing_deg(r[i], r[i + 1], r[i + 2], r[i + 3]);
        out[2] = lateral;
    }
}

/// Plain port of `HazardRouteFilter.nearestSegment`: every segment, for every hazard. The
/// reference the pruned search is tested against.
/// `haz` is `[lat, lon, ...]`, `out` gets `[dist, bearing, lateral]` per hazard.
pub fn nearest_segments_plain(haz: &[f64], route: &[f64], out: &mut [f64]) {
    for (k, h) in haz.chunks_exact(2).enumerate() {
        let f = Frame::new(h[0], h[1]);
        let mut best = f64::MAX;
        let mut best_i = 0;
        let mut i = 0;
        while i + 3 < route.len() {
            let d = f.seg_dist(route, i);
            if d < best {
                best = d;
                best_i = i;
            }
            i += 2;
        }
        f.finish(route, best_i, best, &mut out[k * 3..k * 3 + 3]);
    }
}

/// Bounding box (degrees) of each chunk of [CHUNK] segments: `[minLat, minLon, maxLat, maxLon]`.
pub fn chunk_boxes(route: &[f64]) -> Vec<[f64; 4]> {
    let n_pts = route.len() / 2;
    let n_seg = n_pts.saturating_sub(1);
    let mut boxes = Vec::with_capacity(n_seg.div_ceil(CHUNK));
    let mut s = 0;
    while s < n_seg {
        let e = (s + CHUNK).min(n_seg); // segments s..e use points s..=e
        let mut b = [f64::MAX, f64::MAX, f64::MIN, f64::MIN];
        for p in s..=e {
            let (la, lo) = (route[2 * p], route[2 * p + 1]);
            b[0] = b[0].min(la);
            b[1] = b[1].min(lo);
            b[2] = b[2].max(la);
            b[3] = b[3].max(lo);
        }
        boxes.push(b);
        s = e;
    }
    boxes
}

/// Same answer as [nearest_segments_plain], skipping chunks that cannot hold the nearest segment.
pub fn nearest_segments_pruned(haz: &[f64], route: &[f64], out: &mut [f64]) {
    let n_seg = (route.len() / 2).saturating_sub(1);
    let boxes = chunk_boxes(route);
    let mut lbs = vec![0.0f64; boxes.len()];
    for (k, h) in haz.chunks_exact(2).enumerate() {
        let f = Frame::new(h[0], h[1]);
        // Lower bound of the distance to anything inside each chunk's box, and the most
        // promising chunk.
        let mut seed_c = 0;
        for (c, b) in boxes.iter().enumerate() {
            let gy = (b[0] - f.lat).max(f.lat - b[2]).max(0.0) * M_PER_DEG_LAT;
            let gx = (b[1] - f.lon).max(f.lon - b[3]).max(0.0) * f.m_lon;
            lbs[c] = gx.hypot(gy);
            if lbs[c] < lbs[seed_c] {
                seed_c = c;
            }
        }
        // Exact distance of the best segment in the seed chunk: an upper bound of the answer.
        let mut bound = f64::MAX;
        let s0 = seed_c * CHUNK;
        for s in s0..(s0 + CHUNK).min(n_seg) {
            bound = bound.min(f.seg_dist(route, 2 * s));
        }
        // Margin for rounding: a chunk is skipped only when clearly farther than the bound.
        let limit = bound * (1.0 + 1e-9) + 1e-6;
        // In-order scan, so ties resolve to the first segment exactly like the plain loop.
        let mut best = f64::MAX;
        let mut best_i = 0;
        for (c, &lb) in lbs.iter().enumerate() {
            if lb > limit {
                continue;
            }
            let s0 = c * CHUNK;
            for s in s0..(s0 + CHUNK).min(n_seg) {
                let d = f.seg_dist(route, 2 * s);
                if d < best {
                    best = d;
                    best_i = 2 * s;
                }
            }
        }
        f.finish(route, best_i, best, &mut out[k * 3..k * 3 + 3]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lcg(seed: &mut u64) -> f64 {
        *seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        ((*seed >> 11) as f64) / ((1u64 << 53) as f64)
    }

    fn both(haz: &[f64], route: &[f64]) -> (Vec<u64>, Vec<u64>) {
        let mut a = vec![0.0; haz.len() / 2 * 3];
        let mut b = a.clone();
        nearest_segments_plain(haz, route, &mut a);
        nearest_segments_pruned(haz, route, &mut b);
        // Bit patterns, so NaN markers compare equal too.
        (a.iter().map(|v| v.to_bits()).collect(), b.iter().map(|v| v.to_bits()).collect())
    }

    /// Random-walk route of `n` points with occasional repeated points (zero-length segments).
    fn random_route(n: usize, seed: &mut u64) -> Vec<f64> {
        let mut route = Vec::with_capacity(2 * n);
        let (mut la, mut lo) = (40.0 + lcg(seed), -3.0 + lcg(seed));
        for _ in 0..n {
            if lcg(seed) > 0.05 {
                la += (lcg(seed) - 0.5) * 0.01;
                lo += (lcg(seed) - 0.5) * 0.01;
            }
            route.push(la);
            route.push(lo);
        }
        route
    }

    fn hazards_near(route: &[f64], count: usize, spread: f64, seed: &mut u64) -> Vec<f64> {
        let n = route.len() / 2;
        let mut haz = Vec::with_capacity(2 * count);
        for _ in 0..count {
            let p = (lcg(seed) * n as f64) as usize % n;
            haz.push(route[2 * p] + (lcg(seed) - 0.5) * spread);
            haz.push(route[2 * p + 1] + (lcg(seed) - 0.5) * spread);
        }
        haz
    }

    #[test]
    fn pruned_matches_plain_on_random_routes() {
        let mut seed = 42;
        for trial in 0..60 {
            let n = 2 + (lcg(&mut seed) * 3000.0) as usize;
            let route = random_route(n, &mut seed);
            // On the route, near it, and far from it.
            let spread = [0.0, 0.002, 0.05, 3.0][trial % 4];
            let haz = hazards_near(&route, 300, spread, &mut seed);
            let (a, b) = both(&haz, &route);
            assert_eq!(a, b, "trial {trial}, {n} points");
        }
    }

    #[test]
    fn pruned_matches_plain_at_chunk_boundaries() {
        let mut seed = 7;
        for n in [2, 3, CHUNK, CHUNK + 1, CHUNK + 2, 2 * CHUNK, 2 * CHUNK + 1, 2 * CHUNK + 2, 5 * CHUNK + 1] {
            let route = random_route(n, &mut seed);
            let haz = hazards_near(&route, 200, 0.01, &mut seed);
            let (a, b) = both(&haz, &route);
            assert_eq!(a, b, "{n} points");
        }
    }

    #[test]
    fn ties_go_to_the_first_segment() {
        // The same stretch driven twice (out and back): every distance ties.
        let route = [40.0, -3.0, 40.0, -2.99, 40.0, -3.0, 40.0, -2.99];
        let haz = [40.001, -2.995];
        let mut out = [0.0; 3];
        nearest_segments_pruned(&haz, &route, &mut out);
        assert!((out[1] - 90.0).abs() < 0.01, "eastbound first segment expected, got {out:?}");
        let (a, b) = both(&haz, &route);
        assert_eq!(a, b);
    }

    #[test]
    fn nan_coordinates_give_the_nan_marker_or_are_skipped() {
        // NaN hazard: no segment compares, like Kotlin's null.
        let route = [40.0, -3.0, 40.0, -2.99, 40.01, -2.99];
        let mut out = [0.0; 6];
        nearest_segments_pruned(&[f64::NAN, -3.0, 40.0, f64::NAN], &route, &mut out);
        assert!(out[0].is_nan() && out[3].is_nan(), "{out:?}");
        // NaN route point: its two segments are ignored, the rest still answer.
        let mut seed = 3;
        let mut route = random_route(100, &mut seed);
        route[2 * 40] = f64::NAN;
        let haz = hazards_near(&random_route(100, &mut 3), 50, 0.01, &mut seed);
        let (a, b) = both(&haz, &route);
        assert_eq!(a, b);
        assert!(a.iter().step_by(3).all(|d| !f64::from_bits(*d).is_nan()));
    }

    /// Values printed by the Kotlin `HazardRouteFilter.nearestSegment` for the same input:
    /// (lat, lon, distanceM, bearingDeg, lateralM). The route has a repeated point.
    #[test]
    fn matches_the_kotlin_implementation() {
        let route = [
            40.4168, -3.7038, 40.4200, -3.7000, 40.4200, -3.7000, 40.4300, -3.6900, 40.4250, -3.6700, 40.4100,
            -3.6650,
        ];
        let golden = [
            (40.418, -3.703, 39.26239052631715, 42.11485701931542, 39.26239052631714),
            (40.426, -3.695, 67.38585503158939, 37.27715970507785, 67.38585503158934),
            (40.429, -3.679, 184.8015417813302, 108.17457875959792, 184.8015417813302),
            (40.4, -3.66, 1189.4115364168451, 165.758473781269, 136.93328900627503),
            (40.42, -3.7, 0.0, 42.11485701931542, 0.0),
            (41.5, 2.1, 495678.02196198836, 165.758473781269, 495678.02196198836),
        ];
        for (lat, lon, dist, bearing, lateral) in golden {
            for pruned in [false, true] {
                let mut out = [0.0; 3];
                if pruned {
                    nearest_segments_pruned(&[lat, lon], &route, &mut out);
                } else {
                    nearest_segments_plain(&[lat, lon], &route, &mut out);
                }
                assert!((out[0] - dist).abs() <= 1e-9 * dist.max(1.0), "distance {out:?} vs {dist}");
                assert!((out[1] - bearing).abs() <= 1e-9, "bearing {out:?} vs {bearing}");
                assert!((out[2] - lateral).abs() <= 1e-9 * lateral.abs().max(1.0), "lateral {out:?} vs {lateral}");
            }
        }
    }
}
