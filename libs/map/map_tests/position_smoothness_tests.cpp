#include "testing/testing.hpp"

#include "map/extrapolation/extrapolator.hpp"

#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/my_position_controller.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/mercator.hpp"

#include "platform/location.hpp"

#include "base/scope_guard.hpp"
#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <functional>
#include <random>
#include <string>
#include <vector>

// Drives a simulated car through the real marker controller, camera and animation system, frame by frame,
// and measures what the driver sees: how far the marker moves from one frame to the next compared to the car.
namespace position_smoothness_tests
{
using location::GpsInfo;

double constexpr kStartLat = 36.7;
double constexpr kStartLon = -4.4;
double constexpr kMetersPerDegree = 111194.9;

struct CarState
{
  m2::PointD m_pos{0.0, 0.0};  // Metres east and north of the start.
  double m_bearing = 0.0;      // Degrees.
  double m_speed = 0.0;        // Metres per second.
};

// To measure an older marker or camera, put its sources back, build and run with POSITION_SMOOTHNESS_MEASURE_ONLY=1 and
// POSITION_SMOOTHNESS_OLD_PREDICTION=1.

/// The car: speed and turn rate given as functions of time, integrated in 5 ms steps.
class Drive
{
public:
  using Fn = std::function<double(double)>;

  Drive(double duration, double startBearing, Fn const & speed, Fn const & turnRate)
  {
    CarState state;
    state.m_bearing = startBearing;
    for (double t = 0.0; t <= duration + 1.0; t += kStep)
    {
      state.m_speed = speed(t);
      m_states.push_back(state);
      state.m_bearing += turnRate(t) * kStep;
      double const a = math::DegToRad(state.m_bearing);
      state.m_pos += m2::PointD(std::sin(a), std::cos(a)) * (state.m_speed * kStep);
    }
  }

  CarState At(double t) const
  {
    auto const i = static_cast<size_t>(std::max(0.0, t) / kStep);
    if (i + 1 >= m_states.size())
      return m_states.back();
    auto state = m_states[i];
    state.m_pos += (m_states[i + 1].m_pos - state.m_pos) * (t / kStep - static_cast<double>(i));
    state.m_bearing = std::fmod(state.m_bearing + 720.0, 360.0);
    return state;
  }

  /// The road is the way the car drives: the nearest point of it, never behind |from|, as route matching does.
  CarState Match(m2::PointD const & pt, size_t & from) const
  {
    size_t best = from;
    for (size_t i = from; i < std::min(m_states.size(), from + 800); ++i)
      if (m_states[i].m_pos.SquaredLength(pt) < m_states[best].m_pos.SquaredLength(pt))
        best = i;
    from = best;
    return At(static_cast<double>(best) * kStep);
  }

private:
  static double constexpr kStep = 0.005;
  std::vector<CarState> m_states;
};

m2::PointD ToMercator(m2::PointD const & meters)
{
  return mercator::FromLatLon(kStartLat + meters.y / kMetersPerDegree,
                              kStartLon + meters.x / (kMetersPerDegree * std::cos(math::DegToRad(kStartLat))));
}

m2::PointD ToMeters(m2::PointD const & merc)
{
  return {(mercator::XToLon(merc.x) - kStartLon) * kMetersPerDegree * std::cos(math::DegToRad(kStartLat)),
          (mercator::YToLat(merc.y) - kStartLat) * kMetersPerDegree};
}

GpsInfo MakeFix(double t, CarState const & car)
{
  GpsInfo info;
  info.m_source = location::EAndroidNative;
  info.m_timestamp = 1000.0 + t;
  info.m_latitude = kStartLat + car.m_pos.y / kMetersPerDegree;
  info.m_longitude = kStartLon + car.m_pos.x / (kMetersPerDegree * std::cos(math::DegToRad(kStartLat)));
  info.m_horizontalAccuracy = 4.0;
  info.m_speed = car.m_speed;
  if (car.m_speed > 0.0)
    info.m_bearing = car.m_bearing;
  return info;
}

class Simulator
  : public df::MyPositionController::Listener
  , public df::UserEventStream::Listener
{
public:
  struct Params
  {
    bool m_navigation = false;  // Following a route, tilted map, 30 frames a second; otherwise browsing, 60.
    location::EMyPositionMode m_mode = location::Follow;
    double m_measureFrom = 3.0;
    std::function<void(GpsInfo &)> m_disturb;  // What the receiver makes of the true position; nothing if empty.
  };

  struct Result
  {
    double m_maxStep = 0.0;        // Longest move of the marker in one frame, metres.
    double m_maxExcess = 0.0;      // The same less the car's own move in that frame.
    double m_maxBack = 0.0;        // Longest move against the car's direction in one frame, metres.
    double m_maxTurn = 0.0;        // Largest change of the marker's direction in one frame, degrees.
    double m_maxLag = 0.0;         // Largest distance from the marker to the car, metres.
    double m_meanLag = 0.0;
    double m_lastLag = 0.0;        // In the last frame.
    double m_maxAhead = 0.0;       // Farthest the marker ever was ahead of the car, metres.
    double m_maxPxStep = 0.0;      // Largest move of the marker on the screen in one frame, pixels.
    double m_frozen = 0.0;         // Share of frames in which the car drives and the marker stands still.
    double m_path = 0.0;           // Way of the marker over the ground, metres.
    double m_mapPath = 0.0;        // Way of the map's centre over the ground, metres.
    double m_maxMapStep = 0.0;     // Longest move of the map's centre in one frame, metres.
  };

  Simulator(Drive const & drive, Params const & params) : m_drive(drive), m_params(params)
  {
    df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */);
    ClearAnimations();
    m_stream.SetListener(static_cast<df::UserEventStream::Listener *>(this));
  }

  ~Simulator() override { ClearAnimations(); }

  Result Run(std::string const & name, double duration, std::vector<double> const & fixTimes)
  {
    df::MyPositionController controller({m_params.m_mode, 0.0 /* timeInBackground */, {}, false, false, {}}, nullptr);
    controller.SetListener(static_cast<df::MyPositionController::Listener *>(this));
    m_controller = &controller;
    SCOPE_GUARD(resetController, [this] { m_controller = nullptr; });

    double const frameTime = m_params.m_navigation ? 1.0 / 30.0 : 1.0 / 60.0;
    m_stream.AddEvent(make_unique_dp<df::ResizeEvent>(1080, 2340));
    m_stream.AddEvent(make_unique_dp<df::SetCenterEvent>(ToMercator({0, 0}), 17, false /* isAnim */,
                                                         false /* trackVisibleViewport */, nullptr));
    if (m_params.m_navigation)
      m_stream.AddEvent(make_unique_dp<df::SetAutoPerspectiveEvent>(df::AutoTilt::Driving));

    std::mt19937 rng(20261226);
    std::uniform_real_distribution<double> taskDelay(0.002, 0.030);

    size_t nextFix = 0;
    double nextUpdate = -1.0;
    double fixArrival = 0.0;
    uint64_t runs = 0;
    size_t matched = 0;
    GpsInfo last, beforeLast;
    bool routing = false;

    Result res;
    size_t frames = 0, frozen = 0, moving = 0;
    bool hasPrev = false;
    m2::PointD prevPos{0.0, 0.0}, prevPx{0.0, 0.0}, prevGround{0.0, 0.0};
    double prevBearing = 0.0;
    CarState prevCar;

    for (double t = 0.0; t < duration; t += frameTime)
    {
      // One frame, in the order of FrontendRenderer::RenderFrame.
      bool modelViewChanged, viewportChanged, activeFrame;
      ScreenBase const screen = m_stream.ProcessEvents(modelViewChanged, viewportChanged, activeFrame);
      controller.OnUpdateScreen(screen);
      if (controller.IsModeHasPosition())
      {
        controller.FollowPosition();
        auto const drawn = controller.GetDrawablePosition();
        auto const pos = ToMeters(drawn);
        auto const px = screen.PtoP3d(screen.GtoP(df::AdjustPointForViewport(drawn, screen)));
        auto const ground = ToMeters(screen.GetOrg());
        double const bearing = math::RadToDeg(controller.GetDrawableAzimut());
        auto const car = m_drive.At(t);
        if (hasPrev && t >= m_params.m_measureFrom)
        {
          auto const step = pos - prevPos;
          double const a = math::DegToRad(car.m_bearing);
          m2::PointD const ahead(std::sin(a), std::cos(a));
          double const carStep = (car.m_pos - prevCar.m_pos).Length();
          res.m_maxStep = std::max(res.m_maxStep, step.Length());
          res.m_maxExcess = std::max(res.m_maxExcess, step.Length() - carStep);
          res.m_maxBack = std::max(res.m_maxBack, -m2::DotProduct(step, ahead));
          double const turn = std::fabs(std::remainder(bearing - prevBearing, 360.0));
          res.m_maxTurn = std::max(res.m_maxTurn, turn);
          double const lag = (car.m_pos - pos).Length();
          res.m_maxLag = std::max(res.m_maxLag, lag);
          res.m_meanLag += lag;
          res.m_lastLag = lag;
          res.m_maxAhead = std::max(res.m_maxAhead, m2::DotProduct(pos - car.m_pos, ahead));
          res.m_maxPxStep = std::max(res.m_maxPxStep, (px - prevPx).Length());
          res.m_path += step.Length();
          res.m_mapPath += (ground - prevGround).Length();
          res.m_maxMapStep = std::max(res.m_maxMapStep, (ground - prevGround).Length());
          ++frames;
          if (car.m_speed > 2.0)
          {
            ++moving;
            frozen += step.Length() < 0.05 * carStep;
          }
        }
        hasPrev = true;
        prevPos = pos;
        prevPx = px;
        prevGround = ground;
        prevBearing = bearing;
        prevCar = car;
      }

      df::AnimationSystem::Instance().Advance(frameTime);
      m_stream.AdvanceAutoTilt(frameTime);

      // Messages that came in during the frame: the fix itself, then its repeats every 200 ms.
      double const now = t + frameTime;
      if (nextFix < fixTimes.size() && fixTimes[nextFix] <= now)
      {
        fixArrival = fixTimes[nextFix++];
        beforeLast = last;
        last = MakeFix(fixArrival, m_drive.At(fixArrival));
        if (m_params.m_disturb)
          m_params.m_disturb(last);
        runs = 0;
        nextUpdate = fixArrival + taskDelay(rng);
      }
      if (nextUpdate >= 0.0 && nextUpdate <= now)
      {
        GpsInfo info = Predict(beforeLast, last, runs, nextUpdate - fixArrival);
        ++runs;
        if (info.IsValid())
        {
          if (m_params.m_navigation)
          {
            auto const pt = ToMeters(mercator::FromLatLon(info.m_latitude, info.m_longitude));
            auto const onRoad = m_params.m_disturb ? MatchStanding(pt) : m_drive.Match(pt, matched);
            auto const speed = info.m_speed;
            auto const timestamp = info.m_timestamp;
            info = MakeFix(0.0, onRoad);
            info.m_speed = speed;
            info.m_timestamp = timestamp;
            info.m_bearing = onRoad.m_bearing;
          }
          controller.OnLocationUpdate(info, m_params.m_navigation, screen);
          if (m_params.m_navigation && !routing)
          {
            routing = true;
            controller.EnablePerspectiveInRouting(true);
            controller.ActivateRouting(17 /* zoomLevel */, false /* enableAutoZoom */, true /* isArrowGlued */);
          }
        }
        nextUpdate += 0.2 + taskDelay(rng);
      }
    }

    res.m_meanLag /= std::max<size_t>(frames, 1);
    res.m_frozen = moving == 0 ? 0.0 : static_cast<double>(frozen) / static_cast<double>(moving);
    LOG(LINFO, (name, m_params.m_navigation ? "navigation:" : "browsing:", "max step", res.m_maxStep,
                "m, more than the car", res.m_maxExcess, "m, back", res.m_maxBack, "m, turn", res.m_maxTurn,
                "deg, lag mean", res.m_meanLag, "max", res.m_maxLag, "last", res.m_lastLag, "m, ahead", res.m_maxAhead,
                "m, on screen", res.m_maxPxStep, "px, frozen", res.m_frozen * 100.0, "%, way of the marker", res.m_path,
                "m, of the map", res.m_mapPath, "m, map step", res.m_maxMapStep, "m"));
    return res;
  }

  // MyPositionController::Listener, as FrontendRenderer does it.
  void PositionChanged(m2::PointD const &, bool) override {}
  void ChangeModelView(m2::PointD const & center, int zoomLevel, df::TAnimationCreator const & creator) override
  {
    m_stream.AddEvent(make_unique_dp<df::SetCenterEvent>(center, zoomLevel, true, false, creator));
  }
  void ChangeModelView(double azimuth, df::TAnimationCreator const & creator) override
  {
    m_stream.AddEvent(make_unique_dp<df::RotateEvent>(azimuth, true, creator));
  }
  void ChangeModelView(m2::RectD const & rect, df::TAnimationCreator const & creator) override
  {
    m_stream.AddEvent(make_unique_dp<df::SetRectEvent>(rect, true, df::kDoNotChangeZoom, true, false, creator));
  }
  void ChangeModelView(m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero, int zoomLevel,
                       df::Animation::TAction const & onFinish, df::TAnimationCreator const & creator) override
  {
    m_stream.AddEvent(
        make_unique_dp<df::FollowAndRotateEvent>(userPos, pxZero, azimuth, zoomLevel, true, onFinish, creator));
  }
  void ChangeModelView(double autoScale, m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero,
                       df::TAnimationCreator const & creator) override
  {
    m_stream.AddEvent(make_unique_dp<df::FollowAndRotateEvent>(userPos, pxZero, azimuth, autoScale, creator));
  }

  // UserEventStream::Listener.
  void OnTap(m2::PointD const &, bool) override {}
  void OnForceTap(m2::PointD const &) override {}
  void OnDoubleTap(m2::PointD const &) override {}
  void OnTwoFingersTap() override {}
  bool OnSingleTouchFiltrate(m2::PointD const &, df::TouchEvent::ETouchType) override { return false; }
  void OnDragStarted() override {}
  void OnDragEnded(m2::PointD const &) override {}
  void OnScaleStarted() override {}
  void OnRotated() override {}
  void OnScrolled(m2::PointD const &) override {}
  void CorrectScalePoint(m2::PointD & pt) const override
  {
    if (m_controller)
      m_controller->CorrectScalePoint(pt);
  }
  void CorrectGlobalScalePoint(m2::PointD &) const override {}
  void CorrectScalePoint(m2::PointD &, m2::PointD &) const override {}
  void OnScaleEnded() override {}
  void OnAnimatedScaleEnded() override {}
  void OnTiltStarted() override {}
  void OnTiltEnded() override {}
  void OnTouchMapAction(df::TouchEvent::ETouchType, bool) override {}
  bool OnNewVisibleViewport(m2::RectD const &, m2::RectD const &, bool, m2::PointD &) override { return false; }

private:
  /// Route matching of a car that stands on a straight road: the foot point, which may also move back.
  CarState MatchStanding(m2::PointD const & pt) const
  {
    auto car = m_drive.At(0.0);
    double const a = math::DegToRad(car.m_bearing);
    m2::PointD const dir(std::sin(a), std::cos(a));
    car.m_pos = dir * m2::DotProduct(pt, dir);
    return car;
  }

  GpsInfo Predict(GpsInfo const & beforeLast, GpsInfo const & last, uint64_t runs, double sinceFix) const
  {
    using extrapolation::Extrapolator;
    if (std::getenv("POSITION_SMOOTHNESS_OLD_PREDICTION"))
    {
      uint64_t const ms = runs * 200;
      if (ms >= 2000)
        return {};
      if (m_params.m_navigation && extrapolation::AreCoordsGoodForExtrapolation(beforeLast, last))
        return extrapolation::LinearExtrapolation(beforeLast, last, ms);
      return last;
    }
    auto const ms = static_cast<uint64_t>(sinceFix * 1000.0);
    if (ms >= Extrapolator::kMaxExtrapolationTimeMs)
      return {};
    auto const mode = m_params.m_navigation ? Extrapolator::Mode::Always : Extrapolator::Mode::Driving;
    return Extrapolator::IsPredicted(mode, last) ? extrapolation::PredictMotion(beforeLast, last, ms) : last;
  }

  static void ClearAnimations()
  {
    auto & system = df::AnimationSystem::Instance();
    for (auto const object : {df::Animation::Object::MapPlane, df::Animation::Object::MyPositionArrow})
      system.FinishObjectAnimations(object, false /* rewind */, true /* finishAll */);
    m2::PointD pos;
    double angle;
    system.GetArrowPosition(pos);
    system.GetArrowAngle(angle);
    ScreenBase screen;
    system.GetScreen(screen, screen);
  }

  Drive const & m_drive;
  Params const m_params;
  df::UserEventStream m_stream;
  df::MyPositionController const * m_controller = nullptr;
};

std::vector<double> EverySecond(double until)
{
  std::vector<double> times;
  for (double t = 0.1; t < until; t += 1.0)
    times.push_back(t);
  return times;
}

double Constant50(double)
{
  return 50.0 / 3.6;
}
double Straight(double)
{
  return 0.0;
}

struct Scenario
{
  std::string m_name;
  Drive m_drive;
  double m_duration;
  std::vector<double> m_fixes;
};

std::vector<Scenario> MakeScenarios()
{
  std::vector<Scenario> scenarios;
  scenarios.push_back({"steady 1 Hz, 50 km/h", {30, 40, Constant50, Straight}, 30, EverySecond(30)});
  scenarios.push_back(
      {"steady 1 Hz, 120 km/h", {30, 40, [](double) { return 120.0 / 3.6; }, Straight}, 30, EverySecond(30)});
  scenarios.push_back({"slow, 12 km/h", {30, 40, [](double) { return 12.0 / 3.6; }, Straight}, 30, EverySecond(30)});

  std::vector<double> irregular;
  double const gaps[] = {1.0, 0.6, 1.4, 1.0, 1.8, 0.4, 1.1, 0.9, 1.5, 0.7};
  for (double t = 0.1, i = 0; t < 30.0; t += gaps[static_cast<size_t>(i++) % std::size(gaps)])
    irregular.push_back(t);
  scenarios.push_back({"irregular fixes, 50 km/h", {30, 40, Constant50, Straight}, 30, irregular});

  // 90 degrees in 5 seconds at 30 km/h, from 315 over 0 to 45.
  scenarios.push_back({"turn through north, 30 km/h",
                       {25, 315, [](double) { return 30.0 / 3.6; },
                        [](double t) { return t >= 8.3 && t < 13.3 ? 18.0 : 0.0; }},
                       25,
                       EverySecond(25)});

  // Brakes from 50 km/h with 3.5 m/s^2, stands, no speed noise.
  auto const braking = [](double t) { return std::max(0.0, 50.0 / 3.6 - std::max(0.0, t - 8.35) * 3.5); };
  scenarios.push_back({"stop, 50 km/h", {20, 40, braking, Straight}, 20, EverySecond(20)});
  return scenarios;
}

// What a driver may see. The marker must move in every frame, evenly, not backwards and not beyond the car, stay close
// behind it and keep its place on the screen.
void Check(Scenario const & s, Simulator::Params const & params)
{
  auto const res = Simulator(s.m_drive, params).Run(s.m_name, s.m_duration, s.m_fixes);
  if (std::getenv("POSITION_SMOOTHNESS_MEASURE_ONLY"))
    return;

  double topSpeed = 0.0;
  for (double t = 0.0; t < s.m_duration; t += 0.1)
    topSpeed = std::max(topSpeed, s.m_drive.At(t).m_speed);
  double const carStep = topSpeed / (params.m_navigation ? 30.0 : 60.0);

  TEST_LESS(res.m_maxExcess, carStep * 0.35, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_frozen, 0.01, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_maxBack, 0.02, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_maxAhead, 0.3, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_maxLag, topSpeed * 0.45, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_maxTurn, params.m_navigation ? 3.0 : 2.0, (s.m_name, params.m_navigation));
  TEST_LESS(res.m_maxPxStep, 1.0, (s.m_name, params.m_navigation));
}

UNIT_TEST(PositionSmoothness_Browsing)
{
  for (auto const & s : MakeScenarios())
    Check(s, {false /* navigation */, location::Follow});
}

UNIT_TEST(PositionSmoothness_BrowsingMapNotFollowing)
{
  for (auto const & s : MakeScenarios())
  {
    auto const res = Simulator(s.m_drive, {false /* navigation */, location::NotFollow})
                         .Run(s.m_name + " (map held)", s.m_duration, s.m_fixes);
    if (!std::getenv("POSITION_SMOOTHNESS_MEASURE_ONLY"))
      TEST_LESS(res.m_frozen, 0.01, (s.m_name));
  }
}

UNIT_TEST(PositionSmoothness_Navigation)
{
  for (auto const & s : MakeScenarios())
    Check(s, {true /* navigation */, location::FollowAndRotate});
}

UNIT_TEST(PositionSmoothness_SignalLostAndBack)
{
  auto fixes = EverySecond(30);
  std::erase_if(fixes, [](double t) { return t > 10.5 && t < 18.5; });
  Scenario const s{"signal lost for 8 s, 50 km/h", {30, 40, Constant50, Straight}, 30, fixes};
  for (bool const navigation : {false, true})
  {
    auto const res = Simulator(s.m_drive, {navigation, navigation ? location::FollowAndRotate : location::Follow})
                         .Run(s.m_name, s.m_duration, s.m_fixes);
    if (std::getenv("POSITION_SMOOTHNESS_MEASURE_ONLY"))
      continue;
    // About 100 m to make up for: in 0.3 s, not in one frame, and without passing the car.
    TEST_LESS(res.m_maxStep, navigation ? 13.0 : 7.0, (navigation));
    TEST_LESS(res.m_maxBack, 0.02, (navigation));
    TEST_LESS(res.m_maxAhead, 0.3, (navigation));
    TEST_LESS(res.m_maxPxStep, 1.0, (navigation));
  }
}

// A receiver whose position wanders 1 to 2 m around the car, and whose speed and bearing may be a little wrong too.
std::function<void(GpsInfo &)> WanderingReceiver(bool jumpy, bool noisySpeed)
{
  // Drifting: each error is much like the one before. Jumpy: each is a new one, worse than real receivers.
  double const keep = jumpy ? 0.0 : 0.9;
  std::mt19937 rng(7);
  std::normal_distribution<double> noise(0.0, 1.0);
  double const startEast = noise(rng), startNorth = noise(rng);
  return [=, error = m2::PointD(startEast, startNorth)](GpsInfo & info) mutable
  {
    double const east = noise(rng), north = noise(rng);
    error = error * keep + m2::PointD(east, north) * std::sqrt(1.0 - keep * keep);
    info.m_latitude += error.y / kMetersPerDegree;
    info.m_longitude += error.x / (kMetersPerDegree * std::cos(math::DegToRad(kStartLat)));
    double const speedError = noise(rng) * 0.2, bearing = 180.0 + 60.0 * noise(rng);
    if (!noisySpeed)
      return;
    info.m_speed = std::fabs(info.m_speed + speedError);
    if (info.m_speed < 0.7)
      info.m_bearing = std::fmod(bearing + 720.0, 360.0);
  };
}

Simulator::Params SlowParams(bool navigation, std::function<void(GpsInfo &)> const & disturb)
{
  return {navigation, navigation ? location::FollowAndRotate : location::Follow, 3.0, disturb};
}

bool IsMeasureOnly()
{
  return std::getenv("POSITION_SMOOTHNESS_MEASURE_ONLY") != nullptr;
}

// At a traffic light or parked.
UNIT_TEST(PositionSmoothness_Standing)
{
  Drive const drive{63, 40, [](double) { return 0.0; }, Straight};
  for (bool const navigation : {false, true})
  {
    for (bool const jumpy : {false, true})
    {
      for (bool const noisySpeed : {false, true})
      {
        std::string const name = std::string("standing 1 min, ") + (jumpy ? "jumpy" : "drifting") +
                                 (noisySpeed ? ", speed 0-0.5 m/s" : ", speed 0");
        auto const res = Simulator(drive, SlowParams(navigation, WanderingReceiver(jumpy, noisySpeed)))
                             .Run(name, 63, EverySecond(63));
        if (IsMeasureOnly())
          continue;
        TEST_LESS(res.m_maxStep, 0.7, (name, navigation));
        TEST_LESS(res.m_maxPxStep, 1.0, (name, navigation));
        TEST_LESS(res.m_maxTurn, 0.1, (name, navigation));
        // The map moved 5.6 m browsing and 3.4 m on a route when it ignored steps under a metre.
        if (!jumpy)
          TEST_LESS(res.m_mapPath, navigation ? 3.4 : 5.6, (name, navigation));
      }
    }
  }
}

// A traffic jam, 0.3 to 1 m/s: the marker may wait, but stays near the car.
UNIT_TEST(PositionSmoothness_Creeping)
{
  Drive const drive{63, 40, [](double t) { return 0.65 + 0.35 * std::sin(t * 0.5); }, Straight};
  for (bool const navigation : {false, true})
  {
    for (bool const wandering : {false, true})
    {
      auto const disturb = wandering ? WanderingReceiver(false, true) : [](GpsInfo &) {};
      std::string const name = wandering ? "creeping, drifting" : "creeping, exact";
      auto const res = Simulator(drive, SlowParams(navigation, disturb)).Run(name, 63, EverySecond(63));
      if (IsMeasureOnly())
        continue;
      TEST_LESS(res.m_maxStep, 0.7, (name, navigation));
      TEST_LESS(res.m_maxPxStep, 1.0, (name, navigation));
      TEST_LESS(res.m_maxLag, wandering ? 6.0 : 3.5, (name, navigation));
      if (!wandering)
        TEST_LESS(res.m_maxBack, 0.02, (name, navigation));
    }
  }
}

// Stands for 10 s, then 2 m/s^2 up to 50 km/h.
UNIT_TEST(PositionSmoothness_PullingAway)
{
  Drive const drive{25, 40, [](double t) { return math::Clamp((t - 10.0) * 2.0, 0.0, 50.0 / 3.6); }, Straight};
  for (bool const navigation : {false, true})
  {
    for (bool const wandering : {false, true})
    {
      auto const disturb = wandering ? WanderingReceiver(false, true) : [](GpsInfo &) {};
      std::string const name = wandering ? "pulling away, drifting" : "pulling away, exact";
      auto const res = Simulator(drive, SlowParams(navigation, disturb)).Run(name, 25, EverySecond(25));
      if (IsMeasureOnly())
        continue;
      TEST_LESS(res.m_maxStep, navigation ? 0.9 : 0.45, (name, navigation));
      TEST_LESS(res.m_maxPxStep, 1.0, (name, navigation));
      TEST_LESS(res.m_maxLag, 9.0, (name, navigation));
      if (!wandering)
        TEST_LESS(res.m_maxBack, 0.02, (name, navigation));
    }
  }
}

// One fix 15 m off: the marker goes there and back, evenly, and is held where the car is again.
UNIT_TEST(PositionSmoothness_ParkedWithOutlier)
{
  Drive const drive{30, 40, [](double) { return 0.0; }, Straight};
  for (bool const navigation : {false, true})
  {
    auto const disturb = [](GpsInfo & info)
    {
      if (std::fabs(info.m_timestamp - 1015.1) < 0.01)
        info.m_latitude += 15.0 / kMetersPerDegree;
    };
    auto const res = Simulator(drive, SlowParams(navigation, disturb)).Run("parked, one outlier", 30, EverySecond(30));
    if (IsMeasureOnly())
      continue;
    TEST_LESS(res.m_maxStep, navigation ? 2.5 : 1.5, (navigation));
    TEST_LESS(res.m_maxPxStep, 1.0, (navigation));
    TEST_LESS(res.m_path, 30.5, (navigation));
    TEST_LESS(res.m_lastLag, 0.05, (navigation));
  }
}

// The marker is held where the car stopped, not where a fix from before the stop was.
UNIT_TEST(PositionSmoothness_HeldAtTheStop)
{
  Drive const drive{20, 40, [](double t) { return std::max(0.0, 50.0 / 3.6 - std::max(0.0, t - 8.35) * 3.5); },
                    Straight};
  for (bool const navigation : {false, true})
  {
    auto const res =
        Simulator(drive, SlowParams(navigation, [](GpsInfo &) {})).Run("held at the stop", 20, EverySecond(20));
    if (!IsMeasureOnly())
      TEST_LESS(res.m_lastLag, 0.05, (navigation));
  }
}
}  // namespace position_smoothness_tests
