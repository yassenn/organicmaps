project(map_tests)

set(SRC
  address_tests.cpp
  api_mark_tests.cpp
  bookmarks_test.cpp
  check_mwms.cpp
  coordinate_formats_tests.cpp
  countries_names_tests.cpp
  editor_notes_tests.cpp
  extrapolator_tests.cpp
  feature_getters_tests.cpp
  framework_viewport_tests.cpp
  gps_track_collection_test.cpp
  gps_track_filter_test.cpp
  gps_track_storage_test.cpp
  gps_track_test.cpp
  hazard_mark_tests.cpp
  kmz_unarchive_test.cpp
  mwm_url_tests.cpp
  night3d_look_tests.cpp
  position_marker_gpu_tests.cpp
  position_marker_tests.cpp
  position_smoothness_tests.cpp
  power_manager_tests.cpp
  road_warning_tests.cpp
  share_tests.cpp
  search_api_tests.cpp
  search_mark_lifecycle_tests.cpp
  search_viewport_tests.cpp
  transliteration_test.cpp
  relation_track_tests.cpp
  road_speed_limit_tests.cpp
  route_highlights_tests.cpp
  route_roads_tests.cpp
  routing_manager_tests.cpp
  track_tests.cpp
  # Draws through the real GL pipeline.
  ../../drape_frontend/drape_frontend_tests/shape_test_fixture.cpp
  ../../drape_frontend/drape_frontend_tests/shape_test_fixture.hpp
)

omim_add_test(${PROJECT_NAME} ${SRC} REQUIRE_QT REQUIRE_SERVER)

target_link_libraries(${PROJECT_NAME}
  PRIVATE
    search_tests_support
    generator_tests_support
    platform_tests_support
    map
    qt_tstfrm
)
