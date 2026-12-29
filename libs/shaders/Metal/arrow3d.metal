#include <metal_stdlib>
#include <simd/simd.h>
using namespace metal;

typedef struct
{
  float4x4 u_transform;
  float4x4 u_normalTransform;
  float4 u_color;
  float2 u_texCoordFlipping;
} Uniforms_T;

typedef struct
{
  float3 a_position [[attribute(0)]];
  float3 a_normal [[attribute(1)]];
} Vertex_T;

typedef struct
{
  float4 position [[position]];
  float3 normal;
} Fragment_T;

typedef struct
{
  float3 a_position [[attribute(0)]];
  float2 a_texCoords [[attribute(1)]];
} VertexShadow_T;

typedef struct
{
  float4 position [[position]];
  float intensity;
} FragmentShadow_T;

typedef struct
{
  float3 a_position [[attribute(0)]];
  float3 a_normal [[attribute(1)]];
  float2 a_texCoords [[attribute(2)]];
} VertexTextured_T;

typedef struct
{
  float4 position [[position]];
  float3 normal;
  float2 texCoords;
  float3 view;
} FragmentTextured_T;

vertex Fragment_T vsArrow3d(const Vertex_T in [[stage_in]],
                            constant Uniforms_T & uniforms [[buffer(2)]])
{
  Fragment_T out;
  out.position = uniforms.u_transform * float4(in.a_position, 1.0);
  out.normal = normalize((uniforms.u_normalTransform * float4(in.a_normal, 0.0)).xyz);
  return out;
}

fragment float4 fsArrow3d(const Fragment_T in [[stage_in]],
                          constant Uniforms_T & uniforms [[buffer(0)]])
{
  constexpr float3 kLightDir = float3(0.316, 0.0, 0.948);
  float phongDiffuse = max(0.0, -dot(kLightDir, in.normal));
  return float4((phongDiffuse * 0.5 + 0.5) * uniforms.u_color.rgb, uniforms.u_color.a);
}

vertex FragmentShadow_T vsArrow3dShadow(const VertexShadow_T in [[stage_in]],
                                        constant Uniforms_T & uniforms [[buffer(2)]])
{
  FragmentShadow_T out;
  out.position = uniforms.u_transform * float4(in.a_position, 1.0);
  out.intensity = in.a_texCoords.x;
  return out;
}

fragment float4 fsArrow3dShadow(const FragmentShadow_T in [[stage_in]],
                                constant Uniforms_T & uniforms [[buffer(0)]])
{
  return float4(uniforms.u_color.rgb, uniforms.u_color.a * in.intensity);
}

fragment float4 fsArrow3dOutline(const FragmentShadow_T in [[stage_in]],
                                 constant Uniforms_T & uniforms [[buffer(0)]])
{
  float alpha = smoothstep(0.7, 1.0, in.intensity);
  return float4(uniforms.u_color.rgb, uniforms.u_color.a * alpha);
}

vertex FragmentTextured_T vsArrow3dTextured(const VertexTextured_T in [[stage_in]],
                                            constant Uniforms_T & uniforms [[buffer(3)]])
{
  FragmentTextured_T out;
  out.position = uniforms.u_transform * float4(in.a_position, 1.0);
  out.normal = normalize((uniforms.u_normalTransform * float4(in.a_normal, 0.0)).xyz);
  float4 eye = uniforms.u_normalTransform[3];  // See Arrow3d::CalculateTransform.
  out.view = eye.xyz - (uniforms.u_normalTransform * float4(in.a_position, 0.0)).xyz * eye.w;
  out.texCoords = mix(in.a_texCoords, 1.0 - in.a_texCoords, uniforms.u_texCoordFlipping);
  return out;
}

fragment float4 fsArrow3dTextured(const FragmentTextured_T in [[stage_in]],
                                  constant Uniforms_T & uniforms [[buffer(0)]],
                                  texture2d<float> u_colorTex [[texture(0)]],
                                  sampler u_colorTexSampler [[sampler(0)]])
{
  // The same as arrow3d_textured.fsh.glsl, see the comments there.
  constexpr float3 kLightDir = float3(-0.349, -0.299, -0.888);
  constexpr float3 kSkyColor = float3(0.90, 0.96, 1.04);

  float3 normal = normalize(in.normal);
  float3 view = normalize(in.view);
  float facing = dot(normal, view);
  float alpha = clamp(facing / max(fwidth(facing), 0.0001), 0.0, 1.0);

  float2 dx = dfdx(in.texCoords) * 0.25;
  float2 dy = dfdy(in.texCoords) * 0.25;
  float4 color = 0.25 * (u_colorTex.sample(u_colorTexSampler, in.texCoords + dx + dy) +
                         u_colorTex.sample(u_colorTexSampler, in.texCoords + dx - dy) +
                         u_colorTex.sample(u_colorTexSampler, in.texCoords - dx + dy) +
                         u_colorTex.sample(u_colorTexSampler, in.texCoords - dx - dy));

  float light = mix(0.48, 0.62, 0.5 - 0.5 * normal.z) + 0.40 * max(dot(normal, kLightDir) * 0.75 + 0.25, 0.0);
  light = mix(light, 1.0, clamp(color.a * 10.0 - 9.0, 0.0, 1.0));
  float3 mirrored = reflect(-view, normal);
  float sky = mix(0.22, 0.62, smoothstep(-0.45, 0.10, -mirrored.z)) + 0.38 * smoothstep(0.2, 1.0, -mirrored.z);
  float away = 1.0 - max(facing, 0.0);
  float shine = min(color.a / 0.9, 1.0);
  float gloss = shine * (0.10 + 0.80 * away * away * away * away);
  float sun = 0.6 * shine * pow(max(dot(mirrored, kLightDir), 0.0), 70.0);
  float3 shaded = mix(color.rgb * light, kSkyColor * sky, gloss) + float3(sun);
  return float4(min(shaded, float3(1.0)) * uniforms.u_color.rgb, uniforms.u_color.a * alpha);
}
