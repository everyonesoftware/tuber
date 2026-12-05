import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');

test('Windows executable uses the Root Cellar launcher and the live window uses the deployed theme icon', () => {
  const project = read('apps/windows/YourTube.App/YourTube.App.csproj');
  assert.match(project, /<ApplicationIcon>Assets[\\/]Tuber\.ico<\/ApplicationIcon>/);
  const assets = ['Assets/Tuber.ico', 'Assets/TuberEmberYam.ico', 'Assets/tuber-root-cellar.png', 'Assets/tuber-ember-yam.png'];
  for (const asset of assets) {
    for (const kind of ['Content', 'None']) {
      const remove = [...project.matchAll(new RegExp(`<${kind} Remove="([^"]+)"`, 'g'))].flatMap(item => item[1].split(';'));
      assert.equal(remove.filter(path => path === asset).length, 1, `${asset} removes default ${kind} item`);
    }
    const include = [...project.matchAll(/<Content Include="([^"]+)" CopyToOutputDirectory="PreserveNewest" CopyToPublishDirectory="PreserveNewest"/g)]
      .flatMap(item => item[1].split(';'));
    assert.equal(include.filter(path => path === asset).length, 1, `${asset} copies to build and publish`);
  }
  const appearance = read('apps/windows/YourTube.App/MainWindow.Appearance.cs');
  assert.match(appearance, /ApplyThemeIcons\(palette\.Icon\)/);
  assert.match(appearance, /"tuber-root-cellar\.png", "Tuber\.ico"/);
  assert.match(appearance, /"tuber-ember-yam\.png", "TuberEmberYam\.ico"/);
  const packaging = read('scripts/build-windows.ps1');
  const payload = packaging.slice(packaging.indexOf('function Assert-NativePayload'), packaging.indexOf('function Assert-Feed'));
  for (const asset of assets) assert.ok(payload.includes(`'${asset}'`), `${asset} is required by native packaging`);
});

test('Windows explicitly sets the running taskbar icon from the active theme', () => {
  const icons = read('apps/windows/YourTube.App/MainWindow.IconDiagnostics.cs');
  assert.match(icons, /var iconPath = Path\.Combine\(AppContext\.BaseDirectory, "Assets", asset\);/);
  assert.match(icons, /windowIconResult = IconCall\(\(\) => AppWindow\.SetIcon\(iconPath\)\);/);
  assert.match(icons, /taskbarIconResult = IconCall\(\(\) => AppWindow\.SetTaskbarIcon\(iconPath\)\);/);
});

test('Appearance offers opt-in icon diagnostics and refreshes the report after theme changes', () => {
  const xaml = read('apps/windows/YourTube.App/Shell.xaml');
  assert.match(xaml, /x:Name="AppearanceTheme"[\s\S]*?<Expander x:Name="IconDiagnostics" Header="Taskbar icon diagnostics" IsExpanded="False"[\s\S]*?x:Name="IconDiagnosticsText"[^>]*IsTextSelectionEnabled="True"/);
  const appearance = read('apps/windows/YourTube.App/MainWindow.Appearance.cs');
  assert.match(appearance, /InitializeIconDiagnostics\(\);[\s\S]*?ApplyAppearance\(\);/);
  const icons = read('apps/windows/YourTube.App/MainWindow.IconDiagnostics.cs');
  assert.match(icons, /\.Expanding \+= .*RefreshIconDiagnostics\(\)/);
  assert.match(icons, /if \(C<Expander>\("IconDiagnostics"\)\.IsExpanded\) RefreshIconDiagnostics\(\);/);
  assert.match(icons, /Taskbar API: \{taskbarIconResult\}/);
  assert.match(icons, /the icon actually drawn by the taskbar/);
  assert.match(icons, /SendMessageW\(hwnd, getIcon, size, \(nint\)dpi\)/);
  assert.match(icons, /notSetOnTestedWindows when id is null => "no explicit ID returned \(0x80004005; Windows may infer grouping\)"/);
});

test('the live window publishes a relaunch icon without replacing the installed process identity', () => {
  const icons = read('apps/windows/YourTube.App/MainWindow.IconDiagnostics.cs');
  const shell = read('apps/windows/YourTube.App/TaskbarRelaunch.cs');
  assert.match(icons, /taskbarRelaunch\.Apply\(.*iconPath\)/);
  assert.match(icons, /Shell relaunch: \{taskbarRelaunch\.Status\}/);
  assert.match(shell, /VelopackLocator\.Current/);
  assert.match(shell, /Set\(store, RelaunchIcon, iconResource\);[\s\S]*?Set\(store, AppId, processId\);/);
  assert.match(shell, /GetCurrentProcessExplicitAppUserModelID/);
  const shortcut = read('apps/windows/YourTube.App/TaskbarRelaunch.Shortcut.cs');
  assert.match(shortcut, /SpecialFolder\.Programs/);
  assert.match(shortcut, /ExtendedProperty\("System\.AppUserModel\.ID"\)[\s\S]*?processId, StringComparison\.Ordinal/);
  assert.match(shortcut, /SetIconLocation\(iconPath, 0\)[\s\S]*?Save\(path, true\)[\s\S]*?SHChangeNotify/);
  assert.match(shortcut, /DeleteTab\(hwnd\)[\s\S]*?finally[\s\S]*?AddTab\(hwnd\)/);
  assert.match(shortcut, /SHChangeNotify\(0x2000, 0x1005, path, 0\);[\s\S]*?ScheduleTaskbarRefresh\(hwnd\);/);
  assert.match(shortcut, /timer\.Interval = TimeSpan\.FromSeconds\(1\);\s*timer\.IsRepeating = false;[\s\S]*?if \(!ReferenceEquals\(pendingRefresh, sender\)\) return;[\s\S]*?RefreshTaskbarButton\(hwnd\);/);
  assert.match(shell, /public void Clear\(nint hwnd\)\s*\{\s*CancelTaskbarRefresh\(\);/);
  assert.match(shell, /Path\.Combine\(AppContext\.BaseDirectory, "Assets", "Shell", hash \+ "\.dll"\)/);
  const project = read('apps/windows/YourTube.App/YourTube.App.csproj');
  assert.match(project, /<Csc[^>]*Win32Icon="%\(ShellIconAsset\.FullPath\)"[^>]*TargetType="Library"/s);
  const release = JSON.parse(read('.github/release.json'));
  assert.deepEqual(Object.entries(release.platforms).filter(([, platform]) =>
    platform.inputs.includes('scripts/verify-windows-icon-library.mjs')).map(([name]) => name), ['windows']);
  assert.doesNotMatch(shell, /SetCurrentProcessExplicitAppUserModelID/);
  const window = read('apps/windows/YourTube.App/MainWindow.cs');
  assert.match(window, /OnWindowClosing\(sender, args\);\s*if \(!args\.Cancel\) ClearTaskbarRelaunch\(\);/);
  assert.match(window, /allowWindowClose = true;\s*if \(!closed\)\s*\{\s*ClearTaskbarRelaunch\(\);\s*Close\(\);/);
  assert.match(window, /new WindowsUpdatesPanel\(beforeRestart: ClearTaskbarRelaunch\)/);
  assert.match(window, /updatesPanel\.RestartFailed \+= RestoreTaskbarRelaunch;/);
  assert.match(icons, /if \(!closed\) ApplyThemeIcons\(TuberPalette\.For\(theme\)\.Icon\);/);
  const updater = read('apps/windows/YourTube.App/WindowsUpdatesPanel.cs');
  assert.match(updater, /await flow\.RestartAsync\(\);\s*if \(!disposed && flow\.State\.Phase == UpdatePhase\.Ready\) RestartFailed\?\.Invoke\(\);/);
});
