layout (location = 0) in vec3 v_normal;
layout (location = 1) in vec2 v_texCoords;
layout (location = 2) in vec3 v_view;

layout (location = 0) out vec4 v_FragColor;

layout (binding = 0) uniform UBO
{
  mat4 u_transform;
  mat4 u_normalTransform;
  vec4 u_color;
  vec2 u_texCoordFlipping;
};

layout (binding = 1) uniform sampler2D u_colorTex;

const vec3 kLightDir = vec3(-0.349, -0.299, -0.888);  // To the light. The marker's up is -z.
const vec3 kSkyColor = vec3(0.90, 0.96, 1.04);

void main()
{
  vec3 normal = normalize(v_normal);
  vec3 view = normalize(v_view);
  float facing = dot(normal, view);
  // The surface turns away from the eye at the outline: it fades out over the last pixel there, for smooth edges.
  // The outline fades within a pixel, but not farther than kOutline of the facing: small parts with quickly turning
  // normals, as the tread of a tyre seen from behind and low, are no holes in the marker.
  const float kOutline = 0.1;
  float alpha = clamp(facing / min(max(fwidth(facing), 0.0001), kOutline), 0.0, 1.0);
  // A surface whose normal is well away from the eye is not at the outline either: it is the inner side of a thin part.
  if (facing < -kOutline)
  {
    alpha = clamp(-facing / kOutline - 1.0, 0.0, 1.0);
    normal = -normal;
    facing = -facing;
  }

  // The picture is several times finer than the screen and has no mip levels.
  vec2 dx = dFdx(v_texCoords) * 0.25;
  vec2 dy = dFdy(v_texCoords) * 0.25;
  vec4 color = 0.25 * (texture(u_colorTex, v_texCoords + dx + dy) + texture(u_colorTex, v_texCoords + dx - dy) +
                       texture(u_colorTex, v_texCoords - dx + dy) + texture(u_colorTex, v_texCoords - dx - dy));

  float light = mix(0.48, 0.62, 0.5 - 0.5 * normal.z) + 0.40 * max(dot(normal, kLightDir) * 0.75 + 0.25, 0.0);
  // Alpha over 0.9 is a lamp that is on: as bright from every side.
  light = mix(light, 1.0, clamp(color.a * 10.0 - 9.0, 0.0, 1.0));
  // The alpha channel up to there is gloss: what the surface shows of the sky, more of it at flat angles.
  vec3 mirrored = reflect(-view, normal);
  float sky = mix(0.22, 0.62, smoothstep(-0.45, 0.10, -mirrored.z)) + 0.38 * smoothstep(0.2, 1.0, -mirrored.z);
  float away = 1.0 - max(facing, 0.0);
  float shine = min(color.a / 0.9, 1.0);
  float gloss = shine * (0.10 + 0.80 * away * away * away * away);
  float sun = 0.6 * shine * pow(max(dot(mirrored, kLightDir), 0.0), 70.0);
  vec3 shaded = mix(color.rgb * light, kSkyColor * sky, gloss) + vec3(sun);
  v_FragColor = vec4(min(shaded, vec3(1.0)) * u_color.rgb, u_color.a * alpha);
}
