layout (location = 0) in vec2 v_texCoords;

layout (location = 0) out vec4 v_FragColor;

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

layout (binding = 1) uniform sampler2D u_colorTex;

// The shade of flat ground, synchronized with df::TerrainPatch::kFlatShade.
const float kFlatShade = 180.0 / 255.0;

// Synchronized with df::TerrainPatch and shaders_lib.glsl.
const float kSide = 512.0;
const float kFarTexels = 16.0;
const float kBlendTexels = 48.0;

// The rows of cells of the mesh, synchronized with kShadeCells of terrain_renderer.cpp.
const float kMeshRows = 255.0;

void main()
{
  if (u_isOutlinePass > 1.5)
  {
    // The sky over the end of the map, see df::TerrainRenderer::RenderSky(): its colour is in u_contrastGamma and
    // u_zScale, and its lower edge, u_interpolation of its height, fades into the map.
    float edge = clamp(v_texCoords.y * kMeshRows / u_interpolation, 0.0, 1.0);
    v_FragColor = vec4(u_contrastGamma, u_zScale, edge * edge * u_opacity);
    return;
  }
  // The shade of the fine square of the terrain and of the coarse one around it, see terrainZ(), go over into
  // each other: u_isOutlinePass is 0.5 for the fine one and 1 for the coarse one.
  float part = 1.0;
  if (u_isOutlinePass > 0.25)
  {
    vec2 fine = u_isOutlinePass > 0.75 ? (v_texCoords - 0.5) * kFarTexels + 0.5 : v_texCoords;
    float inside = min(min(fine.x, fine.y), 1.0 - max(fine.x, fine.y)) * kSide;
    part = smoothstep(0.0, kBlendTexels, inside);
    if (u_isOutlinePass > 0.75)
    {
      part = 1.0 - part;
      // Nothing of the coarse ground where the fine one is alone: not its depth either.
      if (part <= 0.0)
        discard;
    }
  }
  float shade = texture(u_colorTex, v_texCoords).r;
  // u_contrastGamma is how dark the shadows and how bright the lit slopes are.
  float dark = max(kFlatShade - shade, 0.0) / kFlatShade * u_contrastGamma.x;
  float light = max(shade - kFlatShade, 0.0) / (1.0 - kFlatShade) * u_contrastGamma.y;
  v_FragColor = vec4(vec3(step(dark, 0.0)), (dark + light) * u_opacity * part);
}
