layout (location = 0) in vec3 a_position;
layout (location = 1) in vec3 a_normal;
layout (location = 2) in vec2 a_colorTexCoord;

#ifdef ENABLE_VTF
layout (location = 0) out LOW_P vec4 v_color;
#else
layout (location = 1) out vec2 v_colorTexCoord;
#endif

layout (location = 2) out float v_light;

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

void main()
{
  vec2 normal = a_normal.xy;
  // A casing keeps its width around a road that grows.
  float halfWidth = (length(normal) - a_normal.z) * u_lineWidthScale + a_normal.z;
  vec2 transformedAxisPos = (vec4(a_position.xy, 0.0, 1.0) * u_modelView).xy;
  // Level from side to side: the height is the one of the axis.
  vec2 z = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, (vec4(transformedAxisPos, 0.0, 1.0) * u_projection).xy,
                        terrainDirection(a_normal.xy));
  if (halfWidth != 0.0)
  {
    transformedAxisPos = calcLineTransformedAxisPos(transformedAxisPos, a_position.xy + normal,
                                                    u_modelView, halfWidth);
  }
#ifdef ENABLE_VTF
  v_color = texture(u_colorTex, a_colorTexCoord);
#else
  v_colorTexCoord = a_colorTexCoord;
#endif
  vec4 pos = vec4(transformedAxisPos, terrainRampDepth(a_position.z, u_terrainRow0, z), 1.0) * u_projection;
  v_light = terrainRoadLight(u_terrainRow0, z);
  gl_Position = applyPivotTransform(pos, u_pivotTransform, z.x);
}
