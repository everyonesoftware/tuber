package com.everyonesoftware.yourtube;

import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
import static android.content.pm.PackageManager.DONT_KILL_APP;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.List;

/** Changes launcher entries without disabling their shared activity or killing playback. */
final class LauncherTheme {
    private final PackageManager packages;
    private final ComponentName root, ember;

    LauncherTheme(Context context) {
        packages = context.getPackageManager();
        String name = context.getPackageName();
        root = new ComponentName(name, name + ".RootCellarLauncher");
        ember = new ComponentName(name, name + ".EmberYamLauncher");
    }

    void apply(PhoneTheme.Palette palette) {
        boolean useEmber = palette == PhoneTheme.Palette.EMBER_YAM;
        // The manifest already enables Root Cellar and disables Ember Yam by default.
        int rootState = useEmber ? COMPONENT_ENABLED_STATE_DISABLED : COMPONENT_ENABLED_STATE_DEFAULT;
        int emberState = useEmber ? COMPONENT_ENABLED_STATE_ENABLED : COMPONENT_ENABLED_STATE_DEFAULT;
        boolean changeRoot = packages.getComponentEnabledSetting(root) != rootState;
        boolean changeEmber = packages.getComponentEnabledSetting(ember) != emberState;
        if (!changeRoot && !changeEmber) return;

        if (Build.VERSION.SDK_INT >= 33 && changeRoot && changeEmber) {
            packages.setComponentEnabledSettings(List.of(
                    new PackageManager.ComponentEnabledSetting(root, rootState, DONT_KILL_APP),
                    new PackageManager.ComponentEnabledSetting(ember, emberState, DONT_KILL_APP)));
        } else {
            // Before atomic updates were available, enable the new entry first.
            if (useEmber && changeEmber) packages.setComponentEnabledSetting(ember, emberState, DONT_KILL_APP);
            if (changeRoot) packages.setComponentEnabledSetting(root, rootState, DONT_KILL_APP);
            if (!useEmber && changeEmber) packages.setComponentEnabledSetting(ember, emberState, DONT_KILL_APP);
        }
    }
}
