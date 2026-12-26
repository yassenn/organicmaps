package app.organicmaps.settings;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.annotation.StringRes;
import androidx.preference.Preference;
import app.organicmaps.R;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.selfinstall.AutoSelfInstallRules;
import app.organicmaps.selfinstall.AutoSelfInstaller;
import app.organicmaps.selfinstall.AutoState;
import app.organicmaps.selfinstall.InstallRecord;
import app.organicmaps.selfinstall.Refusal;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * "Show in Android Auto": tells whether Android Auto will list this app, and reinstalls the app through the phone's own
 * installer when it will not. See {@link AutoSelfInstaller}.
 */
public class AndroidAutoSettingsFragment extends BaseXmlSettingsFragment implements AutoSelfInstaller.Listener
{
  private static final String TAG = AndroidAutoSettingsFragment.class.getSimpleName();

  // The result only says that the installer has closed. After a successful update this process no longer exists.
  private final ActivityResultLauncher<Intent> mInstallLauncher =
      registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                                result -> AutoSelfInstaller.discardCopy(requireContext()));

  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_android_auto;
  }

  @Override
  public void onCreatePreferences(@Nullable Bundle bundle, @Nullable String root)
  {
    super.onCreatePreferences(bundle, root);
    getPreference(getString(R.string.pref_android_auto_reinstall)).setOnPreferenceClickListener(preference -> {
      if (AutoSelfInstaller.isAvailable())
        onReinstallClicked();
      return true;
    });
  }

  @Override
  public void onStart()
  {
    super.onStart();
    requireActivity().setTitle(R.string.auto_self_install_title);
  }

  @Override
  public void onResume()
  {
    super.onResume();
    AutoSelfInstaller.setListener(this);
    updateRecord();
    updateReinstallButton();
  }

  @Override
  public void onPause()
  {
    AutoSelfInstaller.setListener(null);
    super.onPause();
  }

  @Override
  public void onReadyToInstall(@NonNull Intent intent)
  {
    updateReinstallButton();
    try
    {
      mInstallLauncher.launch(intent);
      AutoSelfInstaller.markUsed(requireContext());
    }
    catch (ActivityNotFoundException | SecurityException e)
    {
      Logger.e(TAG, "Can't open the system installer", e);
      AutoSelfInstaller.discardCopy(requireContext());
      showMessage(R.string.auto_self_install_refused_no_installer);
    }
  }

  @Override
  public void onRefused(@NonNull Refusal refusal)
  {
    updateReinstallButton();
    showMessage(getRefusalMessage(refusal));
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private void onReinstallClicked()
  {
    if (!AutoSelfInstaller.isInstallAllowed(requireContext()))
    {
      askToAllowInstall();
      return;
    }
    AutoSelfInstaller.prepare(requireContext());
    updateReinstallButton();
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private void askToAllowInstall()
  {
    new MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.auto_self_install_allow_title)
        .setMessage(R.string.auto_self_install_allow_message)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.auto_self_install_allow_action, (dialog, which) -> openAllowInstallScreen())
        .show();
  }

  @RequiresApi(Build.VERSION_CODES.O)
  private void openAllowInstallScreen()
  {
    try
    {
      startActivity(AutoSelfInstaller.createAllowInstallIntent(requireContext()));
    }
    catch (ActivityNotFoundException e)
    {
      Logger.e(TAG, "No screen to allow installs", e);
      showMessage(R.string.auto_self_install_allow_missing);
    }
  }

  private void updateRecord()
  {
    final boolean isReady = AutoSelfInstaller.getState(requireContext()) == AutoState.READY;
    final Preference status = getPreference(getString(R.string.pref_android_auto_status));
    status.setTitle(isReady ? R.string.auto_self_install_ready : R.string.auto_self_install_not_ready);
    status.setSummary(isReady ? R.string.auto_self_install_ready_summary
                              : R.string.auto_self_install_not_ready_summary);

    final InstallRecord record = AutoSelfInstaller.getInstallRecord(requireContext());
    getPreference(getString(R.string.pref_android_auto_installer)).setSummary(describe(record.getInstaller()));
    getPreference(getString(R.string.pref_android_auto_initiator))
        .setSummary(record.getInitiatorRecorded() ? describe(record.getInitiator())
                                                  : getString(R.string.auto_self_install_source_old_android));
  }

  private void updateReinstallButton()
  {
    final boolean isBusy = AutoSelfInstaller.isBusy();
    final Preference reinstall = getPreference(getString(R.string.pref_android_auto_reinstall));
    reinstall.setEnabled(!isBusy);
    reinstall.setSummary(isBusy ? R.string.auto_self_install_preparing : R.string.auto_self_install_action_summary);
  }

  @NonNull
  private String describe(@Nullable String packageName)
  {
    if (packageName == null)
      return getString(R.string.auto_self_install_source_none);
    if (packageName.equals(AutoSelfInstallRules.PLAY_STORE))
      return getString(R.string.auto_self_install_source_play);
    if (packageName.equals(AutoSelfInstallRules.SHELL))
      return getString(R.string.auto_self_install_source_computer);
    if (AutoSelfInstallRules.INSTANCE.getKNOWN_SYSTEM_INSTALLERS().contains(packageName))
      return getString(R.string.auto_self_install_source_system);
    return packageName;
  }

  @StringRes
  private static int getRefusalMessage(@NonNull Refusal refusal)
  {
    return switch (refusal)
    {
      case SPLIT_APK -> R.string.auto_self_install_refused_split;
      case TEST_ONLY_BUILD -> R.string.auto_self_install_refused_test_only;
      case NO_SYSTEM_INSTALLER -> R.string.auto_self_install_refused_no_installer;
      case NOT_ENOUGH_SPACE -> R.string.auto_self_install_refused_space;
      case COPY_FAILED -> R.string.auto_self_install_refused_copy;
    };
  }

  private void showMessage(@StringRes int message)
  {
    new MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.auto_self_install_refused_title)
        .setMessage(message)
        .setPositiveButton(R.string.auto_self_install_close, null)
        .show();
  }
}
