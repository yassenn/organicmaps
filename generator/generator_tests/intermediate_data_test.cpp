//
//  intermediate_data_test.cpp
//  generator_tool
//
//  Created by Sergey Yershov on 20.08.15.
//  Copyright (c) 2015 maps.me. All rights reserved.
//

#include "testing/testing.hpp"

#include "generator/generate_info.hpp"
#include "generator/intermediate_data.hpp"
#include "generator/intermediate_elements.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"
#include "coding/writer.hpp"

#include "base/logging.hpp"
#include "base/scope_guard.hpp"

#include <cstdint>
#include <string>
#include <vector>

namespace intermediate_data_test
{
UNIT_TEST(Intermediate_Data_PointStorage_UnknownNode)
{
  using feature::GenerateInfo;
  using namespace generator::cache;

  for (auto const type : {GenerateInfo::NodeStorageType::File, GenerateInfo::NodeStorageType::Index})
  {
    std::string const name = GetPlatform().TmpPathForFile();
    SCOPE_GUARD(cleanup, [&name] { Platform::RemoveFileIfExists(name); });
    CreatePointStorageWriter(type, name)->AddPoint(2, 10.0, 20.0);

    auto const reader = CreatePointStorageReader(type, name);
    double lat, lon;
    TEST(reader->GetPoint(2, lat, lon), ());
    TEST_ALMOST_EQUAL_ABS(lat, 10.0, 1.0E-7, ());
    TEST_ALMOST_EQUAL_ABS(lon, 20.0, 1.0E-7, ());

    // Inside of the file, right after its end and far from it.
    base::ScopedLogAbortLevelChanger const noAbort(base::LCRITICAL);
    for (uint64_t const id : {1ULL, 3ULL, 1ULL << 40})
      TEST(!reader->GetPoint(id, lat, lon), (id));
  }
}

UNIT_TEST(Intermediate_Data_empty_way_element_save_load_test)
{
  WayElement e1(1 /* fake osm id */);

  using TBuffer = std::vector<uint8_t>;
  TBuffer buffer;
  MemWriter<TBuffer> w(buffer);

  e1.Write(w);

  MemReader r(buffer.data(), buffer.size());

  WayElement e2(1 /* fake osm id */);

  e2.Read(r);

  TEST_EQUAL(e2.m_nodes.size(), 0, ());
}

UNIT_TEST(Intermediate_Data_way_element_save_load_test)
{
  std::vector<uint64_t> testData = {0, 1, 2, 3, 0xFFFFFFFF, 0xFFFFFFFFFFFFFFFF};

  WayElement e1(1 /* fake osm id */);

  e1.m_nodes = testData;

  using TBuffer = std::vector<uint8_t>;
  TBuffer buffer;
  MemWriter<TBuffer> w(buffer);

  e1.Write(w);

  MemReader r(buffer.data(), buffer.size());

  WayElement e2(1 /* fake osm id */);

  e2.Read(r);

  TEST_EQUAL(e2.m_nodes, testData, ());
}

UNIT_TEST(Intermediate_Data_relation_element_save_load_test)
{
  std::vector<RelationElement::Member> testData = {{1, "inner"}, {2, "outer"}, {3, "unknown"}, {4, "inner role"}};

  RelationElement e1;

  e1.m_nodes = testData;
  e1.m_ways = testData;

  e1.m_tags.emplace("key1", "value1");
  e1.m_tags.emplace("key2", "value2");
  e1.m_tags.emplace("key3", "value3");
  e1.m_tags.emplace("key4", "value4");

  using TBuffer = std::vector<uint8_t>;
  TBuffer buffer;
  MemWriter<TBuffer> w(buffer);

  e1.Write(w);

  MemReader r(buffer.data(), buffer.size());

  RelationElement e2;

  e2.m_nodes.emplace_back(30, "000unknown");
  e2.m_nodes.emplace_back(40, "000inner role");
  e2.m_ways.emplace_back(10, "000inner");
  e2.m_ways.emplace_back(20, "000outer");
  e2.m_tags.emplace("key1old", "value1old");
  e2.m_tags.emplace("key2old", "value2old");

  e2.Read(r);

  TEST_EQUAL(e2.m_nodes, testData, ());
  TEST_EQUAL(e2.m_ways, testData, ());

  TEST_EQUAL(e2.m_tags.size(), 4, ());
  TEST_EQUAL(e2.m_tags["key1"], "value1", ());
  TEST_EQUAL(e2.m_tags["key2"], "value2", ());
  TEST_EQUAL(e2.m_tags["key3"], "value3", ());
  TEST_EQUAL(e2.m_tags["key4"], "value4", ());

  TEST_NOT_EQUAL(e2.m_tags["key1old"], "value1old", ());
  TEST_NOT_EQUAL(e2.m_tags["key2old"], "value2old", ());
}
}  // namespace intermediate_data_test
