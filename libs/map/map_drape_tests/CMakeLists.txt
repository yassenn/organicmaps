project(map_drape_tests)

# Tests that draw through the real GL pipeline. Like drape_tests, whose name is in this one for the filters of
# CMakePresets.json, they need QT_QPA_PLATFORM=offscreen where there is no display.
set(SRC
  position_marker_gpu_tests.cpp
  ../../drape_frontend/drape_frontend_tests/shape_test_fixture.cpp
  ../../drape_frontend/drape_frontend_tests/shape_test_fixture.hpp
)

omim_add_test(${PROJECT_NAME} ${SRC})

target_link_libraries(${PROJECT_NAME} PRIVATE map qt_tstfrm)
