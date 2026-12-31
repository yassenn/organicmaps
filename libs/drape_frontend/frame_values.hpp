#pragma once

#include "drape/glsl_types.hpp"

#include "base/assert.hpp"

#include <type_traits>
#include <utility>

namespace df
{
#define DECLARE_SETTER(name, field)                                                                \
  template <typename T>                                                                            \
  struct Check##name                                                                               \
  {                                                                                                \
  private:                                                                                         \
    static void Detect(...);                                                                       \
    template <typename U>                                                                          \
    static decltype(std::declval<U>().field) Detect(U const &);                                    \
                                                                                                   \
  public:                                                                                          \
    static constexpr bool Value = !std::is_same<void, decltype(Detect(std::declval<T>()))>::value; \
  };                                                                                               \
  template <typename ParamsType>                                                                   \
  std::enable_if_t<Check##name<ParamsType>::Value> name(ParamsType & params) const                 \
  {                                                                                                \
    params.field = field;                                                                          \
  }                                                                                                \
  template <typename ParamsType>                                                                   \
  std::enable_if_t<!Check##name<ParamsType>::Value> name(ParamsType & params) const                \
  {}

struct FrameValues
{
  glsl::mat4 m_projection{1.0f};
  glsl::mat4 m_pivotTransform{1.0f};
  float m_zScale = 1.0f;
  // Whether the walls of a tunnel are around the camera, see road_side.vsh.glsl.
  bool m_isInTunnel = false;
  // See GetMagnification().
  float m_lineWidthScale = 1.0f;
  // The 3D terrain, see terrainZ() in shaders_lib.glsl. Zeros without it.
  glsl::vec4 m_terrainRow0{0.0f, 0.0f, 0.0f, 0.0f};
  glsl::vec4 m_terrainRow1{0.0f, 0.0f, 0.0f, 0.0f};

  template <typename ParamsType>
  void SetTo(ParamsType & params) const
  {
    SetProjection(params);
    SetPivotTransform(params);
    SetZScale(params);
    SetLineWidthScale(params);
    SetTerrainRow0(params);
    SetTerrainRow1(params);
  }

private:
  DECLARE_SETTER(SetProjection, m_projection)
  DECLARE_SETTER(SetPivotTransform, m_pivotTransform)
  DECLARE_SETTER(SetZScale, m_zScale)
  DECLARE_SETTER(SetLineWidthScale, m_lineWidthScale)
  DECLARE_SETTER(SetTerrainRow0, m_terrainRow0)
  DECLARE_SETTER(SetTerrainRow1, m_terrainRow1)
};
}  // namespace df
