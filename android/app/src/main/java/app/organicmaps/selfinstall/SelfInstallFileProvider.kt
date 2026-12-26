package app.organicmaps.selfinstall

import androidx.core.content.FileProvider

/**
 * Serves only the folder with the copy of our own APK, see res/xml/self_install_paths.xml. It is separate from the
 * app's general file provider, which covers much more. Declared in the fdroid manifest only.
 */
class SelfInstallFileProvider : FileProvider()
