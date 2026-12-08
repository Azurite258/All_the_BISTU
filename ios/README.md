# All the BISTU · iOS

北京信息科技大学校园工具的独立 SwiftUI 客户端。项目非学校官方应用。Android 版及其维护者见 [上游项目](https://github.com/Azurite258/All_the_BISTU)。

内置课表是人工编写的演示数据。可使用示例课表、自定义日程和 PDF 阅读器。教务、学习通和校园门户通过各自的登录页面读取本人数据，客户端使用本机缓存。账号相关验收需要在设备上完成登录。

## 构建与试用

使用 Xcode 26 或更新版本与相应的 iOS SDK。最低部署版本为 iOS 16，课程实时活动需 iOS 16.2，原生液态玻璃及预约实时活动需 iOS 26。已验证 Xcode 27.2。

从仓库根目录构建模拟器版本：

```sh
xcodebuild -project ios/BISTU.xcodeproj -scheme BISTU \
  -configuration Release -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO build
```

真机运行时，打开 `ios/BISTU.xcodeproj`，为 **BISTU** 和 **CourseActivity** 两个目标选择同一 Apple Development 团队。如果现有 Bundle ID 无法注册，请同时调整两个目标并保持扩展 ID 以主 App ID 加点号开头。若修改主 App Bundle ID，也应同步 AppInfo.plist 与 LearningBackground 的后台任务标识。然后选择自己的 iPhone，点击 Run。

模拟器包仅能安装到 Xcode 的 iOS 模拟器。开发签名包的安装对象取决于其配置描述文件。面向其他用户的 iPhone 测试包应由维护者通过自己的 Apple Developer 团队签名并提交 TestFlight。

## 验收范围

- 课表、教学日历、日程、课程本地改动、PDF、锁屏课程实时活动及本机通知。
- 教务课表、考试、学分报告、空教室，一卡通与沙河图书馆余量。
- 学习通课程、通知、作业列表、只读详情和后台刷新。尚未接入学习通考试。

真实账号的接口兼容性、系统通知送达和后台调度需要真机验收。项目内没有供贡献者共用的账户、证书或配置描述文件。
