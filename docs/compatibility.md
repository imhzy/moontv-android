# MoonTV 接口兼容性

以下记录基于 MoonTV 服务端和 OrionTV 1.3.14 的接口行为。具体可用功能取决于服务端版本、存储方式和权限。

## 两种连接方法

| 能力 | MoonTV 账号 | MoonTV 生成的 TVBox 订阅 |
| --- | --- | --- |
| 登录 | 根地址和账号密码，兼容本地单密码 | 导入完整配置链接，账号密码留空 |
| 推荐 | 原版分类与 Top 250 | 直接使用公开推荐接口。Top 250 需账号登录 |
| 搜索和详情 | MoonTV 在服务器端访问片源 | 电视访问订阅中的可搜索 JSON 片源，各地网络结果可能不同 |
| 收藏、追更、进度、片头片尾和搜索记录 | 数据库模式跨设备同步，本地单密码模式仅本机保存 | 按站点、订阅用户隔离，保存在电视上 |
| 弹幕 | 从已登录页面发现服务，支持手动设置 | 从公开登录页发现服务，支持手动设置 |
| 直播 | 手动添加 M3U | 可手动添加 M3U |

使用同一 MoonTV 云账号最接近原客户端的使用方式。订阅中的 `pwd` 用于读取片源列表，`un` 用于标识订阅用户。若在导入后另填账号密码，将改用账号登录。订阅模式没有读取或修改该用户云端资料的权限。配置请求禁止跳转，片源和外部弹幕请求使用不携带登录 Cookie 的连接。手机输入在可信局域网以临时 HTTP 传输，含密钥的地址也可直接在电视端输入。

## OrionTV 的 12 个后台路径

| 路径 | 客户端处理 |
| --- | --- |
| `/api/server-config` | GET 站点名称和存储类型 |
| `/api/login` | POST 用户名及密码，接收 auth Cookie，401 后尝试恢复一次 |
| `/api/logout` | POST 并清除本机登录状态 |
| `/api/douban` | GET type、tag、pageSize、pageStart |
| `/api/image-proxy` | GET 编码的 url，账号模式下海报直连返回错误时使用 |
| `/api/search/resources` | GET 账号可用片源 |
| `/api/search` | GET 普通 JSON 和分批结果，支持 sources，跳过重复的汇总结果 |
| `/api/search/one` | GET q、resourceId，原片源详情为空时按片名和 ID 找回 |
| `/api/detail` | GET source、id，校验实际剧集 |
| `/api/favorites` | GET 全部或 key 单条，POST 收藏，DELETE 单条或全部 |
| `/api/playrecords` | GET、POST、DELETE 单条或全部。按 source+id 存储，集数从 1 开始，时间为秒 |
| `/api/searchhistory` | GET、POST，按 keyword 删除或清空 |

另外使用 `/api/followings` 和 `/api/skipconfigs` 同步追更与跳过设置。片尾采用负秒数。对同一片源，优先按后台集数索引恢复播放位置，再尝试匹配集名和集号。

## 订阅和播放

- TVBox 模式支持 MoonTV 返回的可搜索 type 1 JSON 站点，不执行第三方爬虫或脚本。推荐内容通过同站的 `/api/douban/recommends` 获取。
- 弹幕通过 Dandanplay 兼容接口匹配，也可手动搜索和选择剧集。播放器支持 XML 和 JSON 评论。
- 直播支持带 EXTINF 的 M3U 播放列表，实际音视频格式支持取决于电视。

## 外部入口

- 扫码打开临时输入页面，支持表单提交或通过 `/handshake` 配对后向 `/message` 提交。请在可信网络使用。
- 支持 `oriontv://` 的 search、detail、play、favorites、live 和 settings 路径。播放与详情需要确认。链接中的 episodeIndex 从 0 开始，position 使用毫秒。外部链接不能直接更改服务器。
- 客户端和 OrionTV 的安装包签名、私有存储和更新源相互独立。测试步骤参见[测试与复现](testing.md)。
