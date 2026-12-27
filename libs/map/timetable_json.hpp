#pragma once

#include "routing/route.hpp"

#include <string>
#include <vector>

/// The trips of |result| for the route screen, the format is the one of TimetableInfo.java.
/// Empty for a route that has nothing to do with timetables.
std::string GetTimetableJson(routing::RoutesResult const & result, routing::TimetableTime const & time);

/// The list of who made the timetables, each one once.
std::string GetTimetableSourcesJson(std::vector<timetable::FeedInfo> const & feeds);
