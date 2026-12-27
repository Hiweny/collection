# 雪线之上 · 本地媒体收藏夹

一个纯静态的个人媒体收藏工具，用来整理公开分享的图片 / 视频链接。
线上地址：<https://hiweny.github.io/collection/>

## 当前功能

- 粘贴抖音、小红书等公开分享链接自动解析，图片会自动转存到图床，防止防盗链失效
- 直接收藏图片 URL / 多行图片直链（首行可作为标题，整体作为一个图集）
- 图片与视频预览、图集内多图切换
- 搜索与类型筛选
- 浏览器本地保存收藏数据，支持无上限收藏
- 导入 / 导出图集（纯文本，`# 标题 | 平台` + 每行一个直链），导出后再导入顺序与导出前完全一致
- 随机图片展示卡：定时淡入淡出轮播随机收藏图片（可在设置中开关），右下角可一键复制当前图片直链；手动点击切换会重置轮播计时
- 一言：多源轮询（hitokoto / 今日诗词 / xygeng / 山河 json / 山河 text），每轮换一个源起步、失败自动顺延下一个，全部不可用时回退时段问候语
- 随机背景音乐（网易云 / 酷我），播放时封面缓慢旋转
- 自定义页面背景（默认无背景图，使用深色底）：
  - 填入任意图片直链作为固定背景
  - 或选择「随机收藏图片」，每次刷新从已收藏图片中随机抽一张
  - 可调节背景模糊度与亮度；设置保存在浏览器本地
- 图床工具（外链转存 / 本地上传）：
  - 外链转存：粘贴图片外链，转存为 360 图床直链
  - 本地上传：点击选择或拖拽本地图片 / 文件（可多个），由 [pone.rs](https://pone.rs/) 免费文件托管，返回直链
  - 结果可一键复制，图片可预览并直接收藏
- 单文件前端页面，核心逻辑集中在 `index.html`

## 安卓 APK

同仓库提供安卓客户端「雪线之上」，与网页版功能互通，但为了速度与稳定性做了本地化：

- **网页资源本地化**：内置整站 `assets/web/index.html`，由 `shouldInterceptRequest` 直接返回（保持 `https://hiweny.github.io/collection/` 同源，localStorage 数据不丢），启动不再依赖在线版
- **本地解析（不依赖第三方解析接口）**：`LocalParser` 直接抓分享页 / 文章页，从页面内嵌 JSON 提取图集
  - 抖音：`window._ROUTER_DATA` → `videoInfoRes.item_list`（图文 images / 视频 play_addr）
  - 小红书：`window.__INITIAL_STATE__` → `noteDetailMap`（兜底 xhscdn / og:image）
  - 微信公众号：`mmbiz.qpic.cn` 的 data-src 图 + og:title
  - 通用网页：og:image / og:video / 正文 img
  - 网页里原本发给 `api.bugpk.com`、`360_img.php` 的请求由原生拦截接管（`httpGetPublic`）
- **转存兜底**：360 转存失败时自动「本地下载 → pone.rs 上传 → 360 抓 pone」，WebP 先转 PNG（360 不认 WebP）
- **解析结果卡片**：每张图都可「↓ 直接下载到手机（相册 Pictures/Snowline）」或「转存并收藏（360）」
- **收藏图片本地缓存**：收藏 / 导入后按直链把原图下载到 APK 内部存储（`filesDir/colcache`），WebView 请求同一 URL 时由 `shouldInterceptRequest` 直接读本地文件，卡片滑动秒开、不串图
- **导出 / 导入两种模式**：
  - 纯直链：沿用网页版 `snowline-images.txt`（文本 / JSON），导入后自动把图片下载到本地缓存
  - 图片本体：导出 `snowline-bundle.zip`（`manifest.json` + `images/` 原图，每张都带直链），导入时原图直接回填本地缓存并合并收藏
- **本地上传**：pone.rs 多文件上传（可多选 / 拖拽），原生 OkHttp 直连无 CORS 限制
- 应用图标与顶栏 logo 为「米白 → 青蓝 → 琥珀」三段融合渐变
- 由 GitHub Actions 构建并发布，下载最新 Release 中的 APK 即可安装

## 当前结构

```text
collection/
├── index.html              # 网页主文件（GitHub Pages 从根目录托管）
├── android/                # 安卓 WebView 工程
├── .github/workflows/      # APK 构建与发布工作流
├── data/
│   └── collection.json
└── README.md
```

## 数据与隐私

收藏数据与背景设置均保存在浏览器本地（localStorage），项目不提供自己的云端数据库。
APK 端链接解析在本地完成；图床上传依赖第三方公开接口（360 图床、pone.rs 等），其可用性取决于第三方服务当前状态。

## 边界

仅用于收藏公开、本人拥有或已获授权的内容，不绕过登录、付费、DRM 或私密权限。
