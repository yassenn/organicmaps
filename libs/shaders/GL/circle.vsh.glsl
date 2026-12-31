layout (location = 0) in vec3 a_position;
layout (location = 1) in vec3 a_normal;
layout (location = 2) in vec2 a_colorTexCoords;

#ifdef ENABLE_VTF
layout (location = 0) out LOW_P vec4 v_color;
#else
layout (location = 1) out vec2 v_colorTexCoords;
#endif
layout (location = 2) out vec3 v_radius;

layout (location = 3) out float v_light;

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
  vec4 p = vec4(a_position, 1) * u_modelView;
  // The radius that grows with the map, and the direction of the line times kDirectionStep, see line_shape.cpp.
  const float kDirectionStep = 1024.0;
  float direction = floor(a_normal.z / kDirectionStep);
  float growingRadius = a_normal.z - direction * kDirectionStep;
  // The corners of the triangle are two radiuses away.
  float radius = 0.5 * length(a_normal.xy);
  float scale = radius > 0.0 ? 1.0 + growingRadius * (u_lineWidthScale - 1.0) / radius : 1.0;
  // As the line of this join: see line.vsh.glsl.
  vec2 z = terrainRoadZ(u_terrainTex, u_terrainRow0, u_terrainRow1, (p * u_projection).xy, direction - 0.5);
  p.z = (vec4(0.0, 0.0, terrainRampDepth(a_position.z, u_terrainRow0, z), 1.0) * u_modelView).z;
  vec4 pos = vec4(a_normal.xy * scale, 0, 0) + p;
  v_light = terrainRoadLight(u_terrainRow0, z);
  gl_Position = applyPivotTransform(pos * u_projection, u_pivotTransform, z.x);
#ifdef ENABLE_VTF
  v_color = texture(u_colorTex, a_colorTexCoords);
#else
  v_colorTexCoords = a_colorTexCoords;
#endif
  v_radius = vec3(a_normal.xy, radius);
}
