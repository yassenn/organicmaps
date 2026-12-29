layout (location = 0) in vec2 a_position;

layout (location = 0) out vec2 v_texCoords;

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
  vec4 u_terrainRow0;
  vec4 u_terrainRow1;
};

layout (binding = 4) uniform HIGH_P sampler2D u_terrainTex;

void main()
{
  vec4 pos = vec4(a_position, 0.0, 1.0) * u_modelView * u_projection;
  float z = terrainZ(u_terrainTex, u_terrainRow0, u_terrainRow1, pos.xy, kTerrainGround);
  if (g_terrainDepth != kTerrainDepthOff)
  {
    // With the mountains that hide what is behind them, u_interpolation tells what is drawn: the ground for the
    // depth only, which is behind everything on it, or its shade, which is before everything on it.
    if (u_interpolation > 0.5)
    {
      g_terrainDepth = kTerrainDepthSurface;
      pos.z = 1.25 * pos.w;
    }
    else
    {
      g_terrainDepth = kTerrainDepthLine;
      pos.z = -1.25 * pos.w;
    }
  }
  gl_Position = applyPivotTransform(pos, u_pivotTransform, z);
  v_texCoords = a_position;
}
