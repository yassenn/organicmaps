layout (location = 0) in vec3 a_position;
layout (location = 1) in vec3 a_normal;
layout (location = 2) in vec2 a_colorTexCoord;

#ifdef ENABLE_VTF
layout (location = 0) out LOW_P vec4 v_color;
#else
layout (location = 1) out vec2 v_colorTexCoord;
#endif

// How bright, and how opaque.
layout (location = 2) out vec2 v_shade;

layout (binding = 0) uniform UBO
{
  mat4 u_modelView;
  mat4 u_projection;
  mat4 u_pivotTransform;
  vec2 u_contrastGamma;
  float u_opacity;
  float u_zScale;
  float u_interpolation;
  float u_isOutlinePass;
  float u_lineWidthScale;
  vec4 u_terrainRow0;
  vec4 u_terrainRow1;
};

layout (binding = 4) uniform HIGH_P sampler2D u_terrainTex;

#ifdef ENABLE_VTF
layout (binding = 1) uniform sampler2D u_colorTex;
#endif

// What a vertex is, in a_normal.z. Synchronized with SidePoint of line_shape.cpp.
const int kWallAtRoad = 0;
const int kWallAtGround = 1;
const int kBridgeBottom = 2;
const int kRailBottom = 3;
const int kRailTop = 4;
const int kShadow = 5;
const int kMouthBottom = 6;
const int kMouthTop = 7;
const int kBeamBottom = 8;
const int kBeamTop = 9;

const float kBridgeMetres = 2.0;
const float kRailMetres = 1.2;
const float kBeamMetres = 2.5;
const float kMinMouthMetres = 4.0;
// Deeper is a line of a tunnel that ends inside of a mountain, where the next one begins.
const float kMaxMouthMetres = 25.0;
// The shadow is wider than the bridge.
const float kShadowScale = 1.3;

// What is built around a road that is not on the ground: the walls of a ramp or of a cutting, a bridge with its rails
// and its shadow, the mouth of a tunnel.
void main()
{
  int point = int(a_normal.z + 0.5);
  vec2 normal = a_normal.xy;
  vec2 axisPos = (vec4(a_position.xy, 0.0, 1.0) * u_modelView).xy;
  vec2 edgePos = calcLineTransformedAxisPos(axisPos, a_position.xy + normal, u_modelView,
                                            length(normal) * u_lineWidthScale * (point == kShadow ? kShadowScale : 1.0));
  vec2 axis = (vec4(axisPos, 0.0, 1.0) * u_projection).xy;
  vec4 pos = vec4(edgePos, a_position.z, 1.0) * u_projection;
  // The mouth is across the road, and its normal too is the one of the road.
  float direction = terrainDirection(normal);
  vec2 z = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, axis, direction);
  float roadZ = z.x;
  v_shade = vec2(0.0);
  // Nothing is drawn of a shadow right under the bridge.
  if (point == kShadow && z.y - roadZ <= 0.6 * abs(u_terrainRow0.w))
    pos.xy = axis;
  if (u_terrainRow0.w != 0.0)
  {
    // Up is negative, and a unit of the texels is half a metre.
    float metre = 2.0 * abs(u_terrainRow0.w);
    float depth = (roadZ - z.y) / metre;
    if (point <= kWallAtGround)
    {
      // As deep as a road that is far from the ground: the round joins of this road have corners that are not seen, and
      // that would cut a wall whose depth changes along the ramp.
      pos.z = (vec4(edgePos, terrainRampDepth(a_position.z, u_terrainRow0, vec2(4.0 * metre, 0.0)), 1.0) *
               u_projection).z;
      // The other direction of a road is mostly at the same height, and there is nothing between the two. So this is
      // the height beside: right behind the texels of this road.
      vec2 across = pos.xy - axis;
      vec2 texels = vec2(dot(u_terrainRow0.xy, across), dot(u_terrainRow1.xy, across));
      vec2 beside = axis + across * max(1.0, kTerrainBesideTexels / max(length(texels), 0.001));
      vec2 besideZ = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, beside, direction);
      // A road on the ground has no walls, also not beside a cutting: that has its own.
      // And no wall goes below the ground, into a cutting beside, or down from a road that is lower than the ground.
      float groundZ = min(besideZ.x, besideZ.y);
      if (depth > 0.0)
        groundZ = min(groundZ, roadZ);
      groundZ = mix(roadZ, groundZ, smoothstep(0.3, 1.0, abs(depth)));
      if (point == kWallAtGround)
        z.x = groundZ;
      v_shade = vec2((point == kWallAtGround) == (groundZ < roadZ) ? 1.0 : 0.4, 1.0);
    }
    else if (point == kBridgeBottom)
    {
      z.x = max(roadZ, min(z.y, roadZ + kBridgeMetres * metre));
      v_shade = vec2(0.5, 1.0);
    }
    else if (point <= kRailTop)
    {
      if (point == kRailTop)
        z.x -= kRailMetres * metre;
      v_shade = vec2(point == kRailTop ? 1.35 : 1.0, 1.0);
    }
    else if (point == kShadow)
    {
      z.x = z.y;
      v_shade = vec2(0.0, 0.5 * clamp(-0.25 * depth, 0.0, 1.0));
    }
    else
    {
      // The nearer one is over the farther one.
      pos.z = (vec4(edgePos, a_position.z - 5.0 * axis.y, 1.0) * u_projection).z;
      float beamZ = z.y + kBeamMetres * metre;
      if (depth > kMinMouthMetres && depth < kMaxMouthMetres)
        z.x = point == kMouthBottom ? roadZ : (point == kBeamTop ? z.y : beamZ);
      v_shade = vec2(point >= kBeamBottom ? 1.2 : 0.08, 1.0);
    }
  }
#ifdef ENABLE_VTF
  v_color = texture(u_colorTex, a_colorTexCoord);
#else
  v_colorTexCoord = a_colorTexCoord;
#endif
  gl_Position = applyPivotTransform(pos, u_pivotTransform, z.x);
}
