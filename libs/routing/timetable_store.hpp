#pragma once

#include "routing/timetable_trip.hpp"

#include "timetable/planner.hpp"

#include <memory>
#include <mutex>
#include <string>
#include <tuple>
#include <vector>

namespace routing
{
/// The timetables on the phone and the time of travel. Can be used from several threads.
class TimetableStore
{
public:
  static char constexpr kExtension[] = ".sctt";

  explicit TimetableStore(std::string folder) : m_folder(std::move(folder)) {}

  /// Opens the files of the folder when they have changed. A damaged file is left out.
  /// Must not be called on the ui thread. nullptr without any timetable.
  std::shared_ptr<timetable::Planner const> GetPlanner();

  /// The sources of all timetables, for the credits. Not for the ui thread either.
  std::vector<timetable::FeedInfo> GetFeeds();

  TimetableTime GetTime() const;
  void SetTime(TimetableTime const & time);

  /// What the last search found, for the screen when there is no route at all.
  TimetableStatus GetLastStatus() const;
  void SetLastStatus(TimetableStatus status);

private:
  using FileState = std::tuple<std::string, uint64_t, int64_t>;  // Name, size, time of the last change.

  std::string const m_folder;
  mutable std::mutex m_mutex;
  TimetableTime m_time;
  TimetableStatus m_lastStatus = TimetableStatus::NoTimetable;

  std::mutex m_filesMutex;  // Held while files are read, so not the same as for the time.
  std::vector<FileState> m_files;
  std::shared_ptr<timetable::Planner const> m_planner;
};
}  // namespace routing
