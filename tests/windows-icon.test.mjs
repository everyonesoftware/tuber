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
  assert.match(appearance, /var iconPath = Path\.Combine\(AppContext\.BaseDirectory, "Assets", palette\.Icon\);\s*AppWindow\.SetIcon\(iconPath\)/);
  assert.match(appearance, /"tuber-root-cellar\.png", "Tuber\.ico"/);
  assert.match(appearance, /"tuber-ember-yam\.png", "TuberEmberYam\.ico"/);
  const packaging = read('scripts/build-windows.ps1');
  const payload = packaging.slice(packaging.indexOf('function Assert-NativePayload'), packaging.indexOf('function Assert-Feed'));
  for (const asset of assets) assert.ok(payload.includes(`'${asset}'`), `${asset} is required by native packaging`);
});

test('Windows explicitly sets the running taskbar icon from the active theme', () => {
  const appearance = read('apps/windows/YourTube.App/MainWindow.Appearance.cs');
  assert.match(appearance, /var iconPath = Path\.Combine\(AppContext\.BaseDirectory, "Assets", palette\.Icon\);\s*AppWindow\.SetIcon\(iconPath\);\s*AppWindow\.SetTaskbarIcon\(iconPath\);/);
});
