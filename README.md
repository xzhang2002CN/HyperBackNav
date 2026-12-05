# 原生侧滑与三键

在澎湃 OS 4 的「全面屏手势」模式下，同时使用系统自带的返回、主页、最近任务三键，以及小米原生左右侧滑返回。

[下载 APK](https://github.com/xzhang2002CN/HyperBackNav/releases/latest)

## 功能

- **三键与侧滑并用**：在全面屏手势模式下显示系统三键，左右侧滑沿用系统原生返回。
- **保留底部手势**：开启后可从底边上滑回桌面、上滑停顿打开多任务，或横滑切换应用。关闭后仍可使用三键和左右侧滑。
- **三键样式**：可选原生图标、闲时变三点和始终三点。闲时模式在约 15 秒后显示圆点，点按时恢复图标并执行对应操作。
- **隐藏桌面图标**：在模块设置里一键隐藏，之后可从 LSPosed 打开设置并恢复图标。设置页支持简体中文和英文。

## 截图

<p align="center">
  <img src="docs/screenshots/settings.jpg" alt="功能设置：三键和原生侧滑已启用，底部手势已保留，项目主页为 HyperBackNav" width="244">
  <img src="docs/screenshots/button-styles.jpg" alt="三键样式：原生图标、闲时变三点和始终三点" width="244">
  <img src="docs/screenshots/calibration.jpg" alt="导航校准：竖屏和横屏原厂导航边界" width="244">
</p>

## 适配

- **已实测**：小米 15 国行（`dada`），`OS4.0.5.0.XOCCNXM`，Android 17。
- **兼容试用**：其他使用小米桌面的澎湃 OS 4、Android 17 手机。模块会读取本机导航边界并检查所需系统接口，其他机型仍需实测。

## 安装

1. 在已 Root 的手机上安装 APK，并使用支持 API 102 的 LSPosed。
2. 在 LSPosed 启用模块，勾选「系统界面」和「系统框架」，然后重启手机。
3. 首次打开模块，按提示依次读取「经典导航」和「全面屏手势」的原厂边界，读完后进入功能设置。
4. 保持系统使用「全面屏手势」，打开「启用三键与侧滑并用」，然后重启系统界面。首次在模块内重启系统界面时需先授权 Root。

## 回退

关闭模块里的主开关并重启系统界面，即可恢复当前系统导航方式的原厂外观。也可以在 LSPosed 停用模块后重启手机。需要原厂三键时，在系统导航设置选回「经典导航」。

固件升级后，如提示校准失效，请在主开关关闭时重新读取原厂边界。

## 构建

使用 JDK 21 和 Android SDK Platform 37。设置 `JAVA_HOME` 和 `ANDROID_HOME` 后，通过随源码提供的 Gradle Wrapper 构建。

```powershell
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

## 致谢与许可证

设置界面使用 [Miuix](https://github.com/compose-miuix-ui/miuix) 构建，感谢项目贡献者。

项目源码采用 [Apache-2.0](LICENSE)。依赖许可与署名见 [第三方声明](app/src/main/resources/META-INF/THIRD_PARTY_NOTICES.md)。

欢迎适配其他设备。
