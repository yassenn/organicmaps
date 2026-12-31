// This is a library of functions which we are use in our shaders.
// Common (DO NOT modify this comment, it marks up block of common functions).

// Scale factor in shape's coordinates transformation from tile's coordinate
// system.
const float kShapeCoordScalar = 1000.0;

// VS (DO NOT modify this comment, it marks up block of vertex shader functions).

// The ground of the 3D terrain, see df::TerrainPatch for the texels and ScreenBase for the units.
const float kTerrainGround = -1.0;
const float kTerrainDirections = 15.0;
const float kTerrainDirectionTolerance = 2.5;
const float kTerrainGroundRise = 4096.0;
// Synchronized with ScreenBase::kMaxGroundRise.
const float kTerrainMaxRise = 0.75;
const float kTerrainLastTexel = 511.0;
// Synchronized with df::TerrainPatch: the size of a coarse texel in the fine ones, and the width of the edge of
// the fine square where its heights go over into the coarse ones.
const float kTerrainFarTexels = 16.0;
const float kTerrainBlendTexels = 48.0;
// As far from the axis of a road nothing has its height any more: see kStructureHalfWidth of terrain_patch.cpp, and
// a texel for the filter.
const float kTerrainBesideTexels = 2.7;
// Synchronized with drule::kLayerPriorityRange.
const float kTerrainLayerDepth = 1000.0;

// With the 3D terrain whose mountains hide what is behind them (the sign of the unit of height tells it, see
// terrainZ()) the depth of a vertex is its distance from the eye, and the depth of the map layers is only a small
// part of it, for the order of what is at the same place. Areas and lines are not cut along the ground, so they
// go under it and over it between their vertices: for the depth they are taken as nearer to the eye than they
// are, the lines more than the areas under them, and only what is well behind a mountain is hidden by it.
const float kTerrainLayersDepth = 1.0 / 128.0;
const float kTerrainAreaDistance = 0.97;
// The price of the difference: close to the eye a line that should be under an area is drawn over it.
const float kTerrainLineDistance = 0.96;
// How much lower than the ground a tunnel is, in the units of the texels: the ends of bridges are not.
const float kTerrainTunnelDepth = 6.0;
// Of the tilted map: nothing is nearer to the eye or further from it, see ScreenBase::SetRotationAngle().
const float kTerrainNear = 0.75;
const float kTerrainFar = 64.0;
// What a vertex is for the depth, set by terrainZ() for applyPivotTransform() that follows it.
const float kTerrainDepthOff = 0.0;
const float kTerrainDepthArea = 1.0;
const float kTerrainDepthLine = 2.0;
const float kTerrainDepthTunnel = 3.0;
// The ground itself, see terrain_shade.vsh.glsl.
const float kTerrainDepthSurface = 4.0;
float g_terrainDepth = kTerrainDepthOff;

// Direction of a line by its normal, for the tunnels and the bridges that it may go along.
float terrainDirection(vec2 normal)
{
  if (dot(normal, normal) == 0.0)
    return kTerrainGround;
  return fract(atan(normal.x, -normal.y) / 3.14159265) * kTerrainDirections;
}

// How much of the last vertex of terrainRoadZ() is in a tunnel.
float g_terrainTunnel = 0.0;
// How many metres it is under the ground. Close up the heights are cut at kTerrainMaxRise, and do not tell it.
float g_terrainUnder = 0.0;

// The height of what goes in |direction|, the one of the ground, and 1 in a tunnel.
vec3 terrainTexelHeight(HIGH_P sampler2D tex, ivec2 coords, float direction)
{
  ivec4 t = ivec4(texelFetch(tex, coords, 0) * 255.0 + 0.5);
  float ground = float(t.r | ((t.g & 63) << 8));
  int structure = t.a >> 4;
  if (direction >= 0.0 && structure != 0)
  {
    float halfTurn = 0.5 * kTerrainDirections;
    float diff = abs(mod(direction - (float(structure) - 0.5) + halfTurn + kTerrainDirections, kTerrainDirections) - halfTurn);
    if (diff <= kTerrainDirectionTolerance)
    {
      float height = ground + float((t.g >> 6) | (t.b << 2) | ((t.a & 7) << 10)) - kTerrainGroundRise;
      // A tunnel is seen through its mountain.
      if (g_terrainDepth != kTerrainDepthOff && height + kTerrainTunnelDepth < ground)
        g_terrainDepth = kTerrainDepthTunnel;
      return vec3(height, ground, float((t.a >> 3) & 1));
    }
  }
  return vec3(ground, ground, 0.0);
}

// The height at |texel| of the square of texels that begins at the row |firstRow| of the texture.
vec3 terrainHeight(HIGH_P sampler2D tex, vec2 texel, int firstRow, float direction)
{
  vec2 uv = clamp(texel, 0.0, kTerrainLastTexel);
  ivec2 i = min(ivec2(uv), ivec2(kTerrainLastTexel) - 1);
  vec2 f = uv - vec2(i);
  i.y += firstRow;
  vec3 bottom = mix(terrainTexelHeight(tex, i, direction),
                    terrainTexelHeight(tex, i + ivec2(1, 0), direction), f.x);
  vec3 top = mix(terrainTexelHeight(tex, i + ivec2(0, 1), direction),
                 terrainTexelHeight(tex, i + ivec2(1, 1), direction), f.x);
  return mix(bottom, top, f.y);
}

// Normalized z of what goes in |direction|, and of the ground, at |pos| of the map plane.
// |row0| and |row1| are the rows of the transformation from |pos| to the texels, then z in a unit of height and
// the height of the map plane.
vec2 terrainRoadZ(HIGH_P sampler2D tex, vec4 row0, vec4 row1, vec2 pos, float direction)
{
  if (row0.w == 0.0)
    return vec2(0.0);
  if (row0.w > 0.0)
    g_terrainDepth = direction >= 0.0 ? kTerrainDepthLine : kTerrainDepthArea;
  vec2 texel = vec2(dot(row0.xy, pos) + row0.z, dot(row1.xy, pos) + row1.z) - 0.5;
  vec3 height = vec3(0.0);
  // How deep in the square of the fine texels, which are for what is near.
  float inside = min(min(texel.x, texel.y), kTerrainLastTexel - max(texel.x, texel.y));
  if (inside > 0.0)
    height = terrainHeight(tex, texel, 0, direction);
  if (inside < kTerrainBlendTexels)
  {
    // Around it are the coarse texels of the far part of a tilted view, in the second half of the texture. They
    // have the same center, and the heights of one square go over into the ones of the other.
    vec2 farTexel = (texel + 0.5 - 0.5 * (kTerrainLastTexel + 1.0)) / kTerrainFarTexels +
                    0.5 * (kTerrainLastTexel + 1.0) - 0.5;
    vec3 farHeight = terrainHeight(tex, farTexel, int(kTerrainLastTexel) + 1, kTerrainGround);
    height = mix(farHeight, height, smoothstep(0.0, kTerrainBlendTexels, inside));
  }
  g_terrainTunnel = height.z;
  g_terrainUnder = 0.5 * (height.y - height.x);
  return max((row1.w - height.xy) * abs(row0.w), vec2(-kTerrainMaxRise));
}

// Normalized z of the ground, or of what goes in |direction|, at |pos| of the map plane.
float terrainZ(HIGH_P sampler2D tex, vec4 row0, vec4 row1, vec2 pos, float direction)
{
  return terrainRoadZ(tex, row0, row1, pos, direction).x;
}

// The order of the layers is the order of the roads that cross, but a ramp is on the layer of the ground: it is
// put over what is beside it, and stays under the bridges, whose priorities begin at 155 of the next layer while no
// line on the ground has more than 340. |depth| is the one of a line, |metres| is how far it is from the ground.
float terrainRampDepth(float depth, vec4 row0, float metres)
{
  if (row0.w == 0.0 || depth < 0.0 || depth >= kTerrainLayerDepth)
    return depth;
  // From half a metre on, fully from a metre and a half.
  return depth + 0.6 * kTerrainLayerDepth * clamp(abs(metres) - 0.5, 0.0, 1.0);
}

// What is well over the ground is over all layers that are not, and in between is the route, see terrainRouteDepth().
// |under| is g_terrainUnder of it.
float terrainRaisedDepth(float under)
{
  return 10.0 * kTerrainLayerDepth * smoothstep(3.0, 5.0, -under);
}

// The depth of a line of the map, right after its terrainRoadZ().
float terrainLineDepth(float depth, vec4 row0)
{
  return row0.w == 0.0 ? depth : terrainRampDepth(depth, row0, g_terrainUnder) + terrainRaisedDepth(g_terrainUnder);
}

// The depth of the route when the depth of the map is still there: over its road, under the bridges that are over it.
// |depth| is its own, up to some hundreds. Right after its terrainRoadZ().
float terrainRouteDepth(float depth, vec4 row0, float hidden)
{
  if (hidden <= 0.0 || row0.w == 0.0)
    return depth;
  float share = min(0.0005 * depth, 0.9);
  // In a tunnel, see kInTunnel of frontend_renderer.cpp: over the floor of the tunnel, under its walls.
  if (hidden < 0.002)
    return 19600.0 + 300.0 * share;
  // In a cutting only over its ramps: what is over it there is a bridge that is not up itself.
  return mix(9.0 * kTerrainLayerDepth + 1000.0 * share, 945.0 + 35.0 * share, smoothstep(3.0, 5.0, g_terrainUnder)) +
         terrainRaisedDepth(g_terrainUnder);
}

// Whether a tunnel is between the route and the eye, and how much of the route is not seen there. It would look as if it
// went up over the mouth. Deep in a mountain it is only faint. Right after its terrainRoadZ() gave |z| at |pos|.
vec2 terrainTunnelCover(HIGH_P sampler2D tex, vec4 row0, vec4 row1, vec2 pos, float direction, vec2 z,
                           mat4 pivotTransform, float hidden)
{
  // There are no mouths where a road is not so deep, see road_side.vsh.glsl.
  float under = g_terrainUnder;
  if (hidden <= 0.0 || row0.w == 0.0 || under <= 4.0)
    return vec2(0.0);
  // The eye is where x, y and w of the transformation are 0.
  mat3 toEye = mat3(pivotTransform[0].xyw, pivotTransform[1].xyw, pivotTransform[2].xyw);
  vec3 road = vec3(pos, z.x);
  vec3 way = -(inverse(toEye) * pivotTransform[3].xyw) - road;
  float tunnel = g_terrainTunnel;
  float depthKind = g_terrainDepth;
  // A little ahead and a little behind: where a tunnel ends it is a half, however the texels are.
  float angle = direction * 3.14159265 / kTerrainDirections;
  vec2 along = inverse(transpose(mat2(row0.xy, row1.xy))) * (2.0 * vec2(cos(angle), sin(angle)));
  terrainRoadZ(tex, row0, row1, pos + along, direction);
  float ahead = g_terrainTunnel;
  terrainRoadZ(tex, row0, row1, pos - along, direction);
  float around = 0.5 * (ahead + g_terrainTunnel);
  tunnel = abs(ahead - g_terrainTunnel) > 0.5 ? around : max(tunnel, around);
  // To where the ray comes out of the ground.
  way *= clamp((z.y - z.x) / min(way.z, -0.001), 0.0, 1.0);
  const int kSamples = 6;
  for (int i = 2; i <= kSamples; ++i)
  {
    terrainRoadZ(tex, row0, row1, pos + way.xy * float(i) / float(kSamples), direction);
    tunnel = max(tunnel, g_terrainTunnel);
  }
  g_terrainDepth = depthKind;
  return vec2(tunnel, min(hidden, 1.0) * mix(1.0, 0.7, smoothstep(20.0, 30.0, under)));
}

// How bright a road is by its height over the ground, right after its terrainRoadZ(): darker in a cutting, where the sky
// is far, and a little brighter up on a bridge.
float terrainRoadLight()
{
  return 1.0 - 0.5 * clamp(g_terrainUnder / 12.0, 0.0, 1.0) + 0.12 * clamp(-g_terrainUnder / 12.0, 0.0, 1.0);
}

// This function applies a 2D->3D transformation matrix |pivotTransform| to |pivot|.
vec4 applyPivotTransform(vec4 pivot, mat4 pivotTransform, float pivotRealZ)
{
  vec4 transformedPivot = pivot;
  float w = transformedPivot.w;
  transformedPivot.xyw = (pivotTransform * vec4(transformedPivot.xy, pivotRealZ, w)).xyw;
  transformedPivot.z *= transformedPivot.w / w;
  if (g_terrainDepth != kTerrainDepthOff)
  {
    float distance = transformedPivot.w;
    if (g_terrainDepth == kTerrainDepthArea)
      distance *= kTerrainAreaDistance;
    else if (g_terrainDepth == kTerrainDepthLine)
      distance *= kTerrainLineDistance;
    distance = clamp(distance, kTerrainNear, kTerrainFar);
    float depth = ((kTerrainFar + kTerrainNear) - 2.0 * kTerrainFar * kTerrainNear / distance) /
                  (kTerrainFar - kTerrainNear);
    if (g_terrainDepth == kTerrainDepthTunnel)
      depth = -1.0;
    // The layers take two parts of the depth and a half, from -1.25, where the shade of the terrain is, to 1.25
    // of its surface.
    transformedPivot.z = (depth * (1.0 - 2.5 * kTerrainLayersDepth) + transformedPivot.z / transformedPivot.w *
                          kTerrainLayersDepth) * transformedPivot.w;
  }
#ifdef VULKAN
  transformedPivot.y = -transformedPivot.y;
  transformedPivot.z = (transformedPivot.z  + transformedPivot.w) / 2.0;
#endif
  return transformedPivot;
}

// This function applies a 2D->3D transformation matrix to billboards.
vec4 applyBillboardPivotTransform(vec4 pivot, mat4 pivotTransform, float pivotRealZ, vec2 offset)
{
  float logicZ = pivot.z / pivot.w;
  vec4 transformedPivot = pivotTransform * vec4(pivot.xy, pivotRealZ, pivot.w);
  vec4 scale = pivotTransform * vec4(1.0, -1.0, 0.0, 1.0);
  vec4 position = vec4(transformedPivot.xy / transformedPivot.w, logicZ, 1.0) + vec4(offset / scale.w * scale.x, 0.0, 0.0);
#ifdef VULKAN
  position.y = -position.y;
  position.z = (position.z  + position.w) / 2.0;
#endif
  return position;
}

// This function calculates transformed position on an axis for line shaders family.
vec2 calcLineTransformedAxisPos(vec2 originalAxisPos, vec2 shiftedPos, mat4 modelView, float halfWidth)
{
  vec2 p = (vec4(shiftedPos, 0.0, 1.0) * modelView).xy;
  vec2 d = p - originalAxisPos;
  if (dot(d, d) != 0.0)
    return originalAxisPos + normalize(d) * halfWidth;
  else
    return originalAxisPos;
}

// FS (DO NOT modify this comment, it marks up block of fragment shader functions).

// For the fragments: a line has a vertex at the mouth, half in the tunnel, and is cut there.
float terrainTunnelOpacity(vec2 cover)
{
  return 1.0 - cover.y * smoothstep(0.48, 0.56, cover.x);
}

// Shades a fill under an area pattern dot of the given coverage: darkens a light fill by |darken| and lightens a
// dark one by a fixed offset, which, unlike a multiplier, stays visible on near-black fills.
LOW_P vec3 ModulateByPatternDots(LOW_P vec3 color, float darken, float coverage)
{
  const float kLighten = 0.075;
  if (dot(color, vec3(0.2126, 0.7152, 0.0722)) < 0.5)
    return color + coverage * kLighten;
  return color * mix(1.0, darken, coverage);
}
