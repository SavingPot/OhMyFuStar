# 静态侦察报告：福star 课表功能

- 样本：`fustar.apk`，170 MB
- SHA-256：`51ce2bc747036cfcc99ae0d5055f1ce1d8edf9385aa7820184a6acba7bbc1376`
- 包名：`com.systoon.fushida`，versionName `1.9.2`，versionCode `2125075152`
- 构建时间：2025-02-14（zip 条目时间）
- 分析日期：2026-12-16

## 1. 结论先行

**课表功能不在 APK 内，静态提取到此为止。** 三条证据链：

1. 真实业务 dex 被梆梆加固加密，`classes.dex` 只是壳；jadx 只还原出 233 个文件（2.7 MB），全部是壳和第三方 SDK。
2. 应用是服务端驱动的 LEGO 混合框架，首页/办事/微应用都由 `workbench` 和 `appconfig` 接口下发，`hp_page_config.json` 的 `content.config` 就是空的。
3. dex 字符串、`resources.arsc`、LEGO 配置全量搜索「课表 / 课程 / timetable / schedule / kcb」，零命中。

因此下一步必须是**运行时**：抓包 + 动态 dump，而不是继续静态反编译。也不需要 REA——这里没有值得用二进制逆向框架啃的 native 目标（`libRiskStub.so` 只是风控 SDK）。

## 2. 加固与代码分布

| 证据 | 值 |
|---|---|
| `classes.dex` 实际大小 | 31,327,244 B |
| `classes.dex` class_defs | **5** |
| `classes.dex` methods / strings | 163 / 272 |
| dex header `file_size` | 31,327,244（与实际一致，载荷附加在未引用区域） |
| 加固特征 | provider `com.secneo.apkwrapper.CP`、`com.bangcle.everisk`、`assets/RiskStub.dex`、`lib/*/libRiskStub.so` |
| jadx 产出 | 233 个 `.java`，2.7 MB，包名集中在 `com.coralline.sea`（壳）、`com.secneo.apkwrapper`、`com.bangcle.everisk` |

结论：`classes.dex` 是可执行的最小壳，真实 dex 在运行时由 native 层解密加载。静态拿不到业务代码。

## 3. 应用架构：systoon LEGO 混合框架

`assets/LEGO_MODULES_CONFIG/` 下的模块清单：

```
com_legoboot_core            com_systoon_torg          com_systoon_tconfigcenter
com_systoon_customhomepage   com_systoon_tuser         com_systoon_toonauth
com_systoon_tdns             com_systoon_tskin         com_systoon_tsplash
com_systoon_interact_interactive  com_systoon_tshare   com_systoon_tutils
com_email_t_message          com_zhengtoon_tuser       com_systoon_voicetotext
...
```

`uitemplate.json` 定义底部 tab：消息 / 办事 / 主页 / 资讯。
`hp_page_config.json` 只声明 Fragment 类路径，`content.config` 为空 → 首页卡片和微应用列表由服务端返回。

`assets/JsBridge.js`（4.5 KB）暴露 `AEJSBridge`，native 侧对象名是 `toonJSBridge`，协议 `yy://return/_fetchQueue/...`，消息体 base64。H5 与 native 的所有交互都走这里——动态 hook 的首选目标。

### 域名映射（节选，共 42 组）

| 虚拟 host | 真实地址 |
|---|---|
| `api.workbench.torg.systoon.com` | `https://org.app.fjnu.edu.cn/workbench` |
| `api.ocmconfig.systoon.com` | `https://opmp.app.fjnu.edu.cn/appconfig` |
| `api.fushida.visitor.com` | `https://org.app.fjnu.edu.cn/openplatform/touristFu.html` |
| `fsdqrcode.vcard.zhengtoon.com` | `https://fsdqrcode.app.fjnu.edu.cn/virtual-card` |

课表最可能挂在 `workbench`（办事/微应用）体系下，以 H5 形式加载，URL 和用户 token 在接口响应里。

## 4. 间接线索

- AndroidManifest：214 个 activity，深链 scheme `toon://`（推送跳转用）。
- 第三方 SDK：Agora、高德、人脸活体、华为 HMS、腾讯开放平台、神策。与课表无关，但解释了 170 MB 体积。
- `assets/ae/res.zip` 解出来只是一个 488 KB 的 `global.db`（非标准 SQLite），不是 H5 离线包。
- `assets/0.zip` 是表情包资源，不是加固壳。

## 5. 下一步（动态阶段）

### 5.1 抓包定位课表入口

```bash
pipx install mitmproxy
mitmdump -s tools/capture.py --listen-port 8080
```

1. 手机与电脑同网段，Wi-Fi 代理指向电脑 8080，安装 mitmproxy CA。
2. 打开福star → 登录 → 进入课表，观察 `org.app.fjnu.edu.cn/workbench`、`opmp.app.fjnu.edu.cn/appconfig` 的响应。
3. 在响应 JSON 里找课表微应用条目：通常含名称、图标、跳转 URL、是否需要 ticket。
4. 若出现 `Certificate pinning` / TLS 失败：上 frida unpinning（`frida-multiple-unpinning`）。

### 5.2 动态 dump 真实 dex（备选）

如果课表逻辑意外地是原生实现，而不是 H5：

```bash
pipx install frida-tools frida-dexdump
frida-dexdump -U -f com.systoon.fushida
```

dump 出的 dex 放 `work/dump/`，再用 jadx 反编译搜索课表关键词。

### 5.3 运行时桥接观察

```bash
frida -U -f com.systoon.fushida -l tools/frida-dump.js
```

重点看三类日志：
- `WebView.loadUrl`：课表 H5 的完整 URL（通常带 token / ticket 参数）。
- `addJavascriptInterface`：确认 bridge 对象名，后续可 hook `toonJSBridge` 的方法。
- `okhttp`：课表数据接口、鉴权头。

## 6. 决策点

抓完包后按数据形态分叉：

| 观察到的情况 | 推荐做法 |
|---|---|
| 课表是 H5 页面，token 在 URL / cookie | 用同样鉴权直接请求 H5 或内嵌 WebView，工作量最小 |
| 课表是 JSON 接口，签名在 Java 层 | dump dex 后照抄签名逻辑，用 Python/JS 实现 |
| 课表接口签名在 native `.so` | 此时才值得考虑 REA / Ghidra 深入 `libRiskStub.so` 或对应库 |

在拿到抓包结果前，引入 REA 属于过早优化。