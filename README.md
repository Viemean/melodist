# Melodist

简洁的第三方 QQ音乐播放器，支持 Android 8.0+ 与 Android TV 8.0+（API 26+）。

- 支持版本
  - **Android 手机端**
    - 标准版（`mobile`）：`arm64-v8a`、`x86_64`
    - 伪装版（`mobile-originos`）：`arm64-v8a`（伪装 QQ音乐包名 `com.tencent.qqmusic`，以适配 OriginOS 与 ColorOS 灵动岛）
    - 组件（`originos-widget`）：OriginOS 负一屏原子组件，需开启关联启动权限，否则被系统杀死或冻结后无法响应歌曲信息
  - **Android TV 端**
    - 标准版（`tv`）：`arm64-v8a`、`armeabi-v7a`
    - 伪装版（`qqtv`）：`arm64-v8a`、`armeabi-v7a`（伪装 QQ音乐 TV 包名 `com.tencent.qqmusictv` 以通过系统白名单，支持部分厂商桌面音乐卡片与语音点播；目前支持 TCL、雷鸟电视上的小 T 助手，6.20 测试通过，新版本可能存在问题）
- 功能与说明
  - 支持在线播放、本地音乐与 WebDAV，可选 Last.fm 听歌记录同步（需自备 API Key）
  - 手机端支持 HyperOS 3 超级岛歌词（需 Shizuku 授权）
  - 杜比需设备支持 `audio/eac3-joc`（E-AC-3 JOC）或 `audio/ac4`（AC-4）解码器或直通输出才会显示
  - DTS:X 仅在 Android TV 可用，需设备支持 `audio/vnd.dts`、`audio/vnd.dts.hd` 或 `audio/vnd.dts.uhd` 解码器

## 屏幕截图

### Android 手机端

| 主页 | 播放界面 |
| :---: | :---: |
| <img src="docs/screenshots/home.jpg" width="420" alt="手机端主页" /> | <img src="docs/screenshots/player.jpg" width="420" alt="手机端播放界面" /> |

### OriginOS 原子组件与灵动岛

| 负一屏原子组件 | 桌面原子组件与灵动岛 |
| :---: | :---: |
| <img src="docs/screenshots/originos_widget.jpg" width="420" alt="OriginOS 负一屏原子组件" /> | <img src="docs/screenshots/originos_desktop_island.jpg" width="420" alt="OriginOS 桌面原子组件与灵动岛" /> |

### Android TV 端

| 主页 |
| :---: |
| <img src="docs/screenshots/tv_home.jpg" width="840" alt="TV 端主页" /> |

| 播放界面 |
| :---: |
| <img src="docs/screenshots/tv_player.jpg" width="840" alt="TV 端播放界面" /> |

## 免责声明

1. 本项目为非官方客户端，与腾讯及 QQ音乐无关联，仅供个人学习研究与技术交流，严禁用于商业用途。
2. 本应用不提供或存储任何音视频资源，相关内容来自公开网络接口、用户自建 WebDAV 或本地存储，版权归各自权利人所有。
3. 使用本项目产生的版权及其他争议由使用者自行承担。

## 开源协议

本项目基于 [MIT License](LICENSE) 许可协议开源。
