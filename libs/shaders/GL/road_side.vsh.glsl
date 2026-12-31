layout (location = 0) in vec3 a_position;
layout (location = 1) in vec3 a_normal;
layout (location = 2) in vec2 a_colorTexCoord;

#ifdef ENABLE_VTF
layout (location = 0) out LOW_P vec4 v_color;
#else
layout (location = 1) out vec2 v_colorTexCoord;
#endif

// From 0 at the top of the side to 1.
layout (location = 2) out float v_shade;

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

// The side of a road from its edge to the ground beside it: down from a ramp or a bridge, up in a cutting.
void main()
{
  vec2 normal = a_normal.xy;
  vec2 axisPos = (vec4(a_position.xy, 0.0, 1.0) * u_modelView).xy;
  vec2 edgePos = calcLineTransformedAxisPos(axisPos, a_position.xy + normal, u_modelView,
                                            length(normal) * u_lineWidthScale);
  vec2 axis = (vec4(axisPos, 0.0, 1.0) * u_projection).xy;
  vec4 pos = vec4(edgePos, a_position.z, 1.0) * u_projection;
  float direction = terrainDirection(normal);
  vec2 z = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, axis, direction);
  float roadZ = z.x;
  if (u_terrainRow0.w != 0.0)
  {
    pos.z = (vec4(edgePos, terrainRampDepth(a_position.z, u_terrainRow0, z), 1.0) * u_projection).z;
    // The other direction of a road is mostly at the same height, and there is nothing between the two. So this is
    // the height beside: right behind the texels of this road.
    vec2 across = pos.xy - axis;
    vec2 texels = vec2(dot(u_terrainRow0.xy, across), dot(u_terrainRow1.xy, across));
    vec2 beside = axis + across * max(1.0, kTerrainBesideTexels / max(length(texels), 0.001));
    float groundZ = terrainZ(u_terrainTex, u_terrainRow0, u_terrainRow1, beside, direction);
    // Up is negative, and a unit of the texels is half a metre.
    float limit = 2.0 * a_normal.z * abs(u_terrainRow0.w);
    if (a_normal.z != 0.0)
      z.x = min(groundZ, z.x + limit);
    v_shade = z.x > roadZ || (a_normal.z == 0.0 && groundZ < roadZ) ? 1.0 : 0.0;
  }
  else
  {
    v_shade = 0.0;
  }
#ifdef ENABLE_VTF
  v_color = texture(u_colorTex, a_colorTexCoord);
#else
  v_colorTexCoord = a_colorTexCoord;
#endif
  gl_Position = applyPivotTransform(pos, u_pivotTransform, z.x);
}
