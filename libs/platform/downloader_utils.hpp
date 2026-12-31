#pragma once

#include <cstdint>
#include <string>

namespace downloader
{
std::string GetFileDownloadUrl(std::string const & fileName, int64_t dataVersion, uint64_t diffVersion = 0);
/// Every request there costs a redirect, so ask for bigger chunks.
bool IsGitHubReleases(std::string const & url);

/// Joins the server with the url made by GetFileDownloadUrl or a plain file name.
/// GitHub releases ("https://github.com/<owner>/<repo>/releases/download/") have no folders and no spaces in names:
/// "maps/<version>/<file>" is the file of the release "maps-<version>", and a plain file is in the release "maps".
std::string MakeServerUrl(std::string const & server, std::string const & relativeUrl);
bool IsUrlSupported(std::string const & url);
std::string GetFilePathByUrl(std::string const & url);
}  // namespace downloader
