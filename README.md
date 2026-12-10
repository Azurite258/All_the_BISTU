# All the BISTU

集成了许多功能的一站式北京信息科技大学校园APP

简洁，强大，开源，助力各位的大学学习生活！

## 界面

| 课表 | 课程详情 |
| :---: | :---: |
| <img src="docs/screenshots/01-schedule.png" width="280" alt="课表"> | <img src="docs/screenshots/02-course-detail.png" width="280" alt="课程详情"> |
| 周视图：节次 + 上下课时间、单双周、连堂课合并 | 点课程弹出详情，备注 / 编辑 / 复制 / 删除都只改本地 |

| 生活 | 我的 |
| :---: | :---: |
| <img src="docs/screenshots/03-life.png" width="280" alt="生活"> | <img src="docs/screenshots/04-profile.png" width="280" alt="我的"> |
| 一卡通当月消费与流水、图书馆空座、空教室查询 | 三套界面风格、配色、字体、壁纸，全部即时生效 |

>图片版本为v0.20-c版本，后续版本可能略有不同，但肯定大差不差的啦~

## 功能

| 模块 | 说明 |
|---|---|
| **课表** | 周视图网格（节次 / 上课下课时间 / 教室 / 教师），左右滑动切周，支持非本周课程、单双周、连堂课合并 |
| **课程详情** | 点课程弹出详情：备注、仅本周 / 所有周、编辑（换星期/节次）、复制到别的时段、删除、恢复原样 |
| **自定义日程** | 课表右上角「+」新建：名称、开始/结束（日期 + 时间）、重复（永不/每天/每周/工作日）、标签、备注；存本机，按天展开进「学习 → 今日日程」时间线，点条目可改可删 |
| **AI 学习计划** | 学习页按本周真实空闲时段生成周计划，勾选后一键写进日程；只把课程名/时间/教室发给模型，密钥由用户自填、只存本机 |
| **电子课本** | 导入自己的 PDF 教材，按课程名自动归类，内置阅读器（平板双页、阅读进度记忆） |
| **超星学习通** | 登录后同步课程、作业与考试，按截止时间分组（已过截止 / 今天 / 明天 / 本周 / 更晚 / 无截止）；点条目用内置 WebView 打开详情；**作业**截止前 6 小时本地提醒（考试暂不提醒） |
| **考试安排** | 从教务系统拉本人考试：日期时间、考场、座位号，按开考时间排序并给「还有几天」倒计时，已考完的收进底部；超星的「考试」也列在同一页签里（它本质是任务型作业） |
| **本地改动层** | 所有手动改动只存**差异**（`CoursePatch`），不动服务器数据；下次同步后用「认课键」重新贴回去 |
| **学习** | 今日日程、学期概览（含待交作业 / 未读通知）、学业完成查询（学分 / 绩点 / 已修课程） |
| **生活** | 一卡通（本月消费、网费充值、当月流水）、图书馆空座、按教学楼 + 节次查空教室 |
| **提醒** | 课前提醒（AlarmManager 精确闹钟 + WorkManager 每日兜底）覆盖课程和自定义日程，按同一提前量响；超星**作业**按截止前 6 小时单独提醒（考试只列在清单里，不提醒）；另可把整学期课表写进系统日历 |
| **外观** | 三套 UI 风格（原版 / 极简浅色 / iOS 液态玻璃）、深浅主题、配色、字体档位、全局壁纸（蒙层强度可调） |

## 技术栈

- Kotlin 2.2.10 + Jetpack Compose（BOM 2026.02.01）、Material 3
- Android Gradle Plugin 9.4 / Gradle Wrapper、`minSdk 33`（Android 13）、`targetSdk 37`
- 网络：OkHttp，自带 CookieJar 复用 SSO 与超星的会话；登录用 SM2 国密加密（腾讯 Kona）
- HTML 解析：jsoup（超星只有网页端接口，作业/考试都在页面里）
- 本地存储：Room（课表缓存）、DataStore（设置）、`filesDir` 下的 JSON（课程改动快照、超星同步报告、教材索引）
- 后台：WorkManager（每日兜底、超星同步）、AlarmManager（精确提醒）
  
## others

安卓端作者:Azurite

PC端移植:Azurite（测试中，早期开发）

iOS端移植:LuoXS8889（测试中，测试版已上线）

感谢所有帮忙测试的同学！！！

> 非官方项目，与学校无关。通过学校公开的登录流程读取**本人账号**的数据，不提供任何绕过认证的能力。

## 安装

到 [Releases](https://github.com/Azurite258/All_the_BISTU/releases) 下载最新的 APK 直接安装。

- 需要 **Android 13 及以上**
- Release 包用 Android Debug 证书签名（自用分发，不上架任何商店），因此可以覆盖安装历史版本
- 版本号前缀表示状态：`stable-` 日常可用，`beta-` 测试中，`alpha-` 未做完整回归、仅供备份

## 构建

```bash
# 本机与 CI 使用 JDK 25；安装 Android SDK platforms;android-37.0 和 build-tools;36.0.0
export JAVA_HOME=/path/to/jdk
bash ./gradlew :app:assembleDebug        # 调试包
bash ./gradlew :app:testDebugUnitTest    # JVM 单元测试
bash ./gradlew :app:assembleRelease      # 未签名 release 包
```

`app/build.gradle.kts` 里没有配 `signingConfig`，release 包需要自己对齐 + 签名：

```bash
zipalign -p -f 4 app-release-unsigned.apk app-release.apk
apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android \
               --key-pass pass:android --ks-key-alias androiddebugkey app-release.apk
```

## 目录结构

```
app/src/main/java/com/bistu/allthebistu/
├── data/          网络与数据层：CAS/SM2 登录、教务课表、一卡通（信息门户）、空教室、学业报告
│   ├── chaoxing/  超星学习通：会话、接口、HTML 解析、同步报告落盘
│   ├── textbook/  PDF 教材导入与索引
│   ├── reminder/  提醒排程：课程、日程、超星作业（考试不提醒）
│   ├── patch/     课程本地改动层（差异 + 快照 + 纯函数逻辑）
│   └── prefs/     DataStore 设置：风格、主题、配色、字体、壁纸
├── ui/            Compose 界面：课表 / 学习 / 生活 / 我的 + 三套风格令牌
│   ├── chaoxing/  学习通登录页、作业清单、内置 WebView
│   ├── textbook/  教材库与阅读器
│   └── theme/     风格令牌、字体、壁纸
└── MainActivity.kt
app/src/test/      纯 JVM 单元测试（解析、改动层、课表排布等）
```

## 已知限制

- **一卡通没有实时余额**：信息门户只提供当月数据，且这张流水表里没有微信转账充值和开水机水控，所以 App 只展示本月消费、网费充值和逐笔「交易后余额」。实时余额请到微信企业号「信息科大 E 卡通」查看。
- **超星只覆盖本人视角的作业与考试**：课程页、作业页、考试页都是从 HTML 里解析的，学校改版就会失效；「通知未读」的字段语义还没用真实账号验证过。
- **考试安排接口还没用真账号验证**：教务「我的考试安排」的参数和字段是反推的，只有 Debug 构建会将原始报文存到 `files/ExamDumps/`，方便核对字段。
- **横屏未适配**，竖屏是唯一认真调过的方向。
- 学校接口没有公开文档，全部靠抓包与页面反推，随时可能失效。

## 测试账号

App 里带一个**完全离线**的演示账号。登录后演示数据（课表、一卡通、学业）在本地生成，不请求教务系统。

Debug 默认保留这个账号，Release 默认关闭并走正常的统一身份认证。仅在制作内部演示包时，才使用 `-PtestAccount=true` 显式开启；也可用 `-PtestAccount=false` 测试 Debug 下的正常登录流程。

GitHub Actions 在 `main` 推送后先跑 JVM 单测，再上传 Debug APK。正式包不在 CI 中签名或发布。

## 许可证

本项目采用 **Apache License 2.0**，全文见 [LICENSE](LICENSE)，第三方组件声明见 [NOTICE](NOTICE)。

可以自由使用、修改、分发，包括商业用途，但需要做到三件事：

- 保留版权声明与 [NOTICE](NOTICE)（分发二进制时同样适用）；
- 修改过的文件要注明「已修改」；
- 不得使用项目名或作者名义为你的衍生作品背书。

### 免责声明

- 这是**个人学习作品**，与北京信息科技大学官方无关，不代表学校立场，也未获学校授权或认可。
- 教务 / 超星 / 信息门户 / 一卡通的接口都没有公开文档，全部靠抓包与页面反推，随时可能失效。
- 仅限**查询本人的数据**。请勿用于爬取他人数据、自动刷课、代写代考，或任何违反校规校纪的行为；由此产生的后果由使用者自行承担。
- 软件按「现状」提供，不附带任何明示或暗示的担保；学校数据归学校所有。
