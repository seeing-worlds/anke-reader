// 手工铺的 SDK 缺少 package.xml（sdklib 靠它枚举已安装组件），这里补上
import { writeFileSync, existsSync } from 'node:fs';
import path from 'node:path';

const SDK = path.resolve('.toolchain/android-sdk');

const HEAD = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<ns2:repository
    xmlns:ns2="http://schemas.android.com/repository/android/common/01"
    xmlns:ns3="http://schemas.android.com/repository/android/generic/01"
    xmlns:ns4="http://schemas.android.com/sdk/android/repo/addon2/01"
    xmlns:ns5="http://schemas.android.com/sdk/android/repo/repository2/01"
    xmlns:ns6="http://schemas.android.com/sdk/android/repo/sys-img2/01">
`;

const LICENSES = `  <license id="android-sdk-license" type="text">Accepted via local mirror install.</license>
`;

const platform = (api, revMajor, display) => `${HEAD}${LICENSES}  <localPackage path="platforms;android-${api}" obsolete="false">
    <type-details xsi:type="ns5:platformDetailsType" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
      <api-level>${api}</api-level>
      <codename></codename>
    </type-details>
    <revision><major>${revMajor}</major></revision>
    <display-name>${display}</display-name>
  </localPackage>
</ns2:repository>
`;

const buildTools = (major, minor, micro, display) => `${HEAD}${LICENSES}  <localPackage path="build-tools;${major}.${minor}.${micro}" obsolete="false">
    <type-details xsi:type="ns5:buildToolsDetailsType" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"/>
    <revision><major>${major}</major><minor>${minor}</minor><micro>${micro}</micro></revision>
    <display-name>${display}</display-name>
  </localPackage>
</ns2:repository>
`;

const targets = [
  { file: path.join(SDK, 'platforms/android-35/package.xml'), xml: platform(35, 2, 'Android SDK Platform 35') },
  { file: path.join(SDK, 'build-tools/35.0.0/package.xml'), xml: buildTools(35, 0, 0, 'Android SDK Build-Tools 35') },
];

for (const t of targets) {
  if (!existsSync(path.dirname(t.file))) {
    console.log('skip (目录不存在):', t.file);
    continue;
  }
  writeFileSync(t.file, t.xml, 'utf8');
  console.log('写入', t.file);
}

console.log('android.jar 存在:', existsSync(path.join(SDK, 'platforms/android-35/android.jar')));
