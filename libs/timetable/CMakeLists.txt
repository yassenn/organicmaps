project(timetable)

set(SRC
  planner.cpp
  planner.hpp
  timetable.cpp
  timetable.hpp
)

omim_add_library(${PROJECT_NAME} ${SRC})

target_link_libraries(${PROJECT_NAME}
  PUBLIC
    base
    coding
    geometry
)

omim_add_test_subdirectory(timetable_tests)
