project(timetable_tests)

set(SRC
  planner_tests.cpp
  real_trips_tests.cpp
  router_tests.cpp
  test_file.hpp
  timetable_tests.cpp
)

omim_add_test(${PROJECT_NAME} ${SRC})

target_link_libraries(${PROJECT_NAME} PRIVATE routing timetable platform)
