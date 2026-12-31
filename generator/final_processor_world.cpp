#include "generator/final_processor_world.hpp"
#include "generator/feature_builder.hpp"
#include "generator/final_processor_utils.hpp"

#include "platform/platform.hpp"

#include "coding/internal/file_data.hpp"

#include "base/assert.hpp"
#include "base/file_name_utils.hpp"
#include "base/logging.hpp"

#include "defines.hpp"

namespace generator
{
using namespace feature;

WorldFinalProcessor::WorldFinalProcessor(std::string const & temporaryMwmPath,
                                         std::string const & coastlineGeomFilename)
  : FinalProcessorIntermediateMwmInterface(FinalProcessorPriority::CountriesOrWorld)
  , m_temporaryMwmPath(temporaryMwmPath)
  , m_worldTmpFilename(base::JoinPath(m_temporaryMwmPath, WORLD_FILE_NAME) + DATA_FILE_EXTENSION_TMP)
  , m_coastlineGeomFilename(coastlineGeomFilename)
{}

void WorldFinalProcessor::Process()
{
  // The result is written to the same file.
  auto const unsortedFilename = m_worldTmpFilename + ".unsorted";
  Platform::RemoveFileIfExists(unsortedFilename);
  if (Platform::IsFileExistsByFullPath(m_worldTmpFilename))
    CHECK(base::RenameFileX(m_worldTmpFilename, unsortedFilename), (m_worldTmpFilename));

  WorldGenerator generator(m_worldTmpFilename, m_coastlineGeomFilename, m_popularPlacesFilename);
  LOG(LINFO, ("Process World features"));
  ForEachFeatureRawFormatOrdered(unsortedFilename, [&generator](FeatureBuilder && fb) { generator.Process(fb); });
  Platform::RemoveFileIfExists(unsortedFilename);

  LOG(LINFO, ("Merge World lines"));
  generator.DoMerge();
}

}  // namespace generator
