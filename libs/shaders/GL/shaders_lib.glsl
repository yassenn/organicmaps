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

// The height of what goes in |direction|, and of the ground.
vec2 terrainTexelHeight(HIGH_P sampler2D tex, ivec2 coords, float direction)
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
      float height = float((t.g >> 6) | (t.b << 2) | ((t.a & 15) << 10));
      // A tunnel is seen through its mountain.
      if (g_terrainDepth != kTerrainDepthOff && height + kTerrainTunnelDepth < ground)
        g_terrainDepth = kTerrainDepthTunnel;
      return vec2(height, ground);
    }
  }
  return vec2(ground);
}

// The height at |texel| of the square of texels that begins at the row |firstRow| of the texture.
vec2 terrainHeight(HIGH_P sampler2D tex, vec2 texel, int firstRow, float direction)
{
  vec2 uv = clamp(texel, 0.0, kTerrainLastTexel);
  ivec2 i = min(ivec2(uv), ivec2(kTerrainLastTexel) - 1);
  vec2 f = uv - vec2(i);
  i.y += firstRow;
  vec2 bottom = mix(terrainTexelHeight(tex, i, direction),
                    terrainTexelHeight(tex, i + ivec2(1, 0), direction), f.x);
  vec2 top = mix(terrainTexelHeight(tex, i + ivec2(0, 1), direction),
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
  vec2 height = vec2(0.0);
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
    vec2 farHeight = terrainHeight(tex, farTexel, int(kTerrainLastTexel) + 1, kTerrainGround);
    height = mix(farHeight, height, smoothstep(0.0, kTerrainBlendTexels, inside));
  }
  return max((row1.w - height) * abs(row0.w), vec2(-kTerrainMaxRise));
}

// Normalized z of the ground, or of what goes in |direction|, at |pos| of the map plane.
float terrainZ(HIGH_P sampler2D tex, vec4 row0, vec4 row1, vec2 pos, float direction)
{
  return terrainRoadZ(tex, row0, row1, pos, direction).x;
}

// The order of the layers is the order of the roads that cross, but a ramp is on the layer of the ground: it is
// put over what is beside it, and stays under the bridges, whose priorities begin at 155 of the next layer while no
// line on the ground has more than 340. |depth| is the one of a line, |z| is from terrainRoadZ() with the same |row0|.
float terrainRampDepth(float depth, vec4 row0, vec2 z)
{
  if (row0.w == 0.0 || depth < 0.0 || depth >= kTerrainLayerDepth)
    return depth;
  // From half a metre on, fully from a metre and a half. The unit of height is half a metre.
  return depth + 0.6 * kTerrainLayerDepth * clamp(0.5 * abs(z.x - z.y) / abs(row0.w) - 0.5, 0.0, 1.0);
}

// How well the route is seen, |z| from terrainRoadZ(): faint as deep as a tunnel under a street is, or it would look as
// if it went up over the mouth. A cutting under one street is so deep only right before the mouth.
float terrainTunnelOpacity(vec4 row0, vec2 z)
{
  if (row0.w == 0.0)
    return 1.0;
  float metres = 0.5 * (z.x - z.y) / abs(row0.w);
  return mix(1.0, 0.3, smoothstep(10.5, 11.5, metres));
}

// How bright a road is by its height over the ground, |z| from terrainRoadZ(): darker in a cutting, where the sky is
// far, and a little brighter up on a bridge.
float terrainRoadLight(vec4 row0, vec2 z)
{
  if (row0.w == 0.0)
    return 1.0;
  float metres = 0.5 * (z.y - z.x) / abs(row0.w);
  return 1.0 + 0.5 * clamp(metres / 12.0, -1.0, 0.0) + 0.12 * clamp(metres / 12.0, 0.0, 1.0);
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

// Shades a fill under an area pattern dot of the given coverage: darkens a light fill by |darken| and lightens a
// dark one by a fixed offset, which, unlike a multiplier, stays visible on near-black fills.
LOW_P vec3 ModulateByPatternDots(LOW_P vec3 color, float darken, float coverage)
{
  const float kLighten = 0.075;
  if (dot(color, vec3(0.2126, 0.7152, 0.0722)) < 0.5)
    return color + coverage * kLighten;
  return color * mix(1.0, darken, coverage);
}
