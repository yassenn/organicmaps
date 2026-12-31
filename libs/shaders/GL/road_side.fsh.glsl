#ifdef ENABLE_VTF
layout (location = 0) in LOW_P vec4 v_color;
#else
layout (location = 1) in vec2 v_colorTexCoord;
layout (binding = 1) uniform sampler2D u_colorTex;
#endif
layout (location = 2) in vec2 v_shade;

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
  float u_lineWidthScale;
  vec4 u_terrainRow0;
  vec4 u_terrainRow1;
};

void main()
{
  // Where there is no shadow nothing is hidden by it.
  if (v_shade.y < 0.01)
    discard;
#ifdef ENABLE_VTF
  LOW_P vec4 color = v_color;
#else
  LOW_P vec4 color = texture(u_colorTex, v_colorTexCoord);
#endif
  // Concrete: greyer than the road, and not seen through as the line of a tunnel is.
  LOW_P vec3 concrete = mix(color.rgb, vec3(dot(color.rgb, vec3(0.3, 0.59, 0.11))), 0.5);
  // A rail with its bright coping, and a lamp. Synchronized with kRailShade and kLampShade of road_side.vsh.glsl.
  float shade = v_shade.x > 2.9 ? (v_shade.x > 3.7 ? 1.3 : 0.8) : v_shade.x;
  LOW_P vec3 shaded = shade > 1.9 ? vec3(1.0, 0.95, 0.82) : min(concrete * shade, vec3(1.0));
  v_FragColor = vec4(shaded, u_opacity * v_shade.y);
}
