#ifdef ENABLE_VTF
layout (location = 0) in LOW_P vec4 v_color;
#else
layout (location = 1) in vec2 v_colorTexCoords;
layout (binding = 1) uniform sampler2D u_colorTex;
#endif
layout (location = 2) in vec3 v_radius;
layout (location = 3) in float v_light;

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

const float aaPixelsCount = 2.5;

void main()
{
#ifdef ENABLE_VTF
  LOW_P vec4 finalColor = v_color;
#else
  LOW_P vec4 finalColor = texture(u_colorTex, v_colorTexCoords);
#endif
  finalColor.rgb *= v_light;
  // The radius grows with the map, the pixels do not: a wide line would have a notch at the join.
  float smallRadius = v_radius.z - aaPixelsCount / max(u_lineWidthScale, 1.0);
  float stepValue = smoothstep(smallRadius * smallRadius, v_radius.z * v_radius.z,
                               v_radius.x * v_radius.x + v_radius.y * v_radius.y);
  finalColor.a = finalColor.a * u_opacity * (1.0 - stepValue);
  // The corners around the circle would hide what is under a bridge.
  if (finalColor.a < 0.01)
    discard;
  v_FragColor = finalColor;
}
