#pragma once

#include "drape_frontend/map_shape.hpp"

#include "drape/batcher.hpp"
#include "drape/framebuffer.hpp"
#include "drape/render_bucket.hpp"
#include "drape/render_state.hpp"
#include "drape/texture_manager.hpp"

#include "shaders/program_manager.hpp"

#include <QtGui/QImage>

#include <functional>
#include <memory>
#include <vector>

namespace df::test_support
{
/// GPU-based test fixture for MapShape subclasses.
/// Renders shapes through the real OpenGL shader pipeline to an offscreen FBO.
///
/// Usage:
///   ShapeTestFixture fixture;
///   fixture.Render("Test Name", 400, 300, [](ShapeTestFixture & f)
///   {
///     f.AddShape(make_unique_dp<LineShape>(spline, params));
///   });
///   QImage const & img = fixture.GetLastImage();
///
class ShapeTestFixture
{
public:
  using ShapeCreatorFn = std::function<void(ShapeTestFixture &)>;

  /// Create shapes, render them through the GPU pipeline, and store the result as QImage.
  /// Handles GL context lifecycle (RunTestInOpenGLOffscreenEnvironment).
  /// @param createShapes — functor that calls AddShape() to populate geometry.
  void Render(char const * title, uint32_t width, uint32_t height, ShapeCreatorFn const & createShapes);

  /// Add a shape to the current batch. Only valid inside the Render() callback.
  void AddShape(drape_ptr<MapShape> && shape);

  /// Draw something that is not a MapShape, after the shapes. Only valid inside the Render() callback.
  using DrawFn = std::function<void(ref_ptr<dp::GraphicsContext>, ref_ptr<gpu::ProgramManager>)>;
  /// White by default. Only valid inside the Render() callback.
  void SetBackground(dp::Color const & color) { m_background = color; }
  void AddDrawing(DrawFn && fn) { m_drawings.push_back(std::move(fn)); }
  ref_ptr<dp::GraphicsContext> GetContext() { return make_ref(m_context); }
  ref_ptr<dp::TextureManager> GetTextureManager() { return make_ref(m_texMng); }

  /// The last rendered frame; valid after Render() returns.
  QImage const & GetLastImage() const { return m_lastImage; }

private:
  void Init(uint32_t width, uint32_t height);
  void Flush();
  void Render();
  void ReleaseGLResources();

  struct BucketEntry
  {
    dp::RenderState m_state;
    drape_ptr<dp::RenderBucket> m_bucket;
  };

  uint32_t m_width = 0;
  uint32_t m_height = 0;
  drape_ptr<dp::Framebuffer> m_framebuffer;

  std::unique_ptr<dp::GraphicsContext> m_context;
  std::unique_ptr<dp::TextureManager> m_texMng;
  std::unique_ptr<gpu::ProgramManager> m_progMng;
  std::unique_ptr<dp::Batcher> m_batcher;

  std::vector<BucketEntry> m_buckets;
  std::vector<DrawFn> m_drawings;
  QImage m_lastImage;
  dp::Color m_background = dp::Color::White();
};
}  // namespace df::test_support
