#include "testing/testing.hpp"

#include "generator/final_processor_utils.hpp"

#include "platform/platform_tests_support/scoped_file.hpp"

#include "indexer/classificator_loader.hpp"

#include "base/geo_object_id.hpp"

#include <vector>

namespace final_processor_utils_test
{
using namespace feature;

UNIT_TEST(FinalProcessorUtils_ForEachOrdered)
{
  classificator::Load();

  std::vector<FeatureBuilder> fbs;
  // Not in the order of ids, points and lines are mixed.
  for (uint64_t const id : {5, 1, 9, 3, 7, 2})
  {
    FeatureBuilder fb;
    double const x = static_cast<double>(id);
    if (id % 3 == 0)
      fb.SetCenter({x, x});
    else
    {
      fb.SetLinear();
      fb.AssignPoints({{x, 0}, {x, 1}, {x, 2}});
    }
    fb.AddType(classif().GetTypeByPath({"highway", "primary"}));
    fb.AddOsmId(base::MakeOsmWay(id));
    fbs.push_back(fb);
  }

  platform::tests_support::ScopedFile const file("ordered.mwm.tmp",
                                                 platform::tests_support::ScopedFile::Mode::DoNotCreate);
  {
    FeatureBuilderWriter<> writer(file.GetFullPath());
    for (auto const & fb : fbs)
      writer.Write(fb);
  }

  std::vector<FeatureBuilder> result;
  generator::ForEachFeatureRawFormatOrdered(file.GetFullPath(),
                                            [&result](FeatureBuilder && fb) { result.push_back(std::move(fb)); });

  generator::Order(fbs);
  TEST_EQUAL(result.size(), fbs.size(), ());
  for (size_t i = 0; i < fbs.size(); ++i)
    TEST(result[i].IsExactEq(fbs[i]), (i, result[i], fbs[i]));
}

UNIT_TEST(FinalProcessorUtils_ForEachOrdered_NoFile)
{
  generator::ForEachFeatureRawFormatOrdered("no_such_file.mwm.tmp", [](FeatureBuilder &&) { TEST(false, ()); });
}
}  // namespace final_processor_utils_test
