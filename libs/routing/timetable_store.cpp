#include "routing/timetable_store.hpp"

#include "base/logging.hpp"

#include <algorithm>
#include <exception>
#include <filesystem>
#include <system_error>

namespace routing
{
std::shared_ptr<timetable::Planner const> TimetableStore::GetPlanner()
{
  namespace fs = std::filesystem;
  std::vector<FileState> files;
  std::error_code error;
  for (fs::directory_iterator it(m_folder, error), end; !error && it != end; it.increment(error))
  {
    std::error_code ignored;
    if (it->path().extension() != kExtension || !it->is_regular_file(ignored))
      continue;
    files.emplace_back(it->path().string(), it->file_size(ignored),
                       it->last_write_time(ignored).time_since_epoch().count());
  }
  std::sort(files.begin(), files.end());

  std::lock_guard lock(m_filesMutex);
  if (files == m_files)
    return m_planner;

  timetable::Planner::Files timetables;
  for (auto const & file : files)
  {
    auto const & path = std::get<0>(file);
    try
    {
      timetables.push_back(std::make_shared<timetable::Timetable const>(path));
    }
    catch (std::exception const & e)  // Also no memory for a file with absurd sizes.
    {
      LOG(LWARNING, ("The timetable", path, "is not used:", e.what()));
    }
  }
  m_files = std::move(files);
  m_planner = timetables.empty() ? nullptr : std::make_shared<timetable::Planner const>(std::move(timetables));
  return m_planner;
}

std::vector<timetable::FeedInfo> TimetableStore::GetFeeds()
{
  std::vector<timetable::FeedInfo> feeds;
  if (auto const planner = GetPlanner())
  {
    for (auto const & file : planner->GetFiles())
      for (size_t i = 0; i < file->m_feeds.size(); ++i)
        feeds.push_back(file->GetFeed(i));
  }
  return feeds;
}

TimetableTime TimetableStore::GetTime() const
{
  std::lock_guard lock(m_mutex);
  return m_time;
}

void TimetableStore::SetTime(TimetableTime const & time)
{
  std::lock_guard lock(m_mutex);
  m_time = time;
}

TimetableStatus TimetableStore::GetLastStatus() const
{
  std::lock_guard lock(m_mutex);
  return m_lastStatus;
}

void TimetableStore::SetLastStatus(TimetableStatus status)
{
  std::lock_guard lock(m_mutex);
  m_lastStatus = status;
}
}  // namespace routing
