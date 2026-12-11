# 第 11 棒 · 真 blob 上传通道（RealAttachmentUploader）

分支 `tmp/r11-blob`，基线 `6cdc242`。只改本 worktree，未 push、未切分支。

## 一、结论

附件上传不再是内存假实现：真源分支的 `ChatState` 拿到的是一个走 `/ui/blob*` 六条真实
HTTP 路由、带 `ui/blob.token` 设备 Bearer、按分片推进度、能靠 HEAD 续传、失败会 DELETE
中止的 `RealAttachmentUploader`。

**仍然缺的那一环是「文件从哪来」**：三端都没有文件选择器（`grep FilePicker|filePicker|
openFile` 在 `composeApp/src/` 下零命中），`PendingAttachment` 只带 name/mime/size。
本棒按约定不做选择器，真源默认注入 `NoPickerByteSource`：它在**发出任何 HTTP 之前**把
上传变成一条可重试失败 chip，detail 写「还没有文件选择器…（选文件需后续棒次）」。没有
假成功，也没有编造字节。

**第二条更硬的边界（必须先知道）**：`ui/blob.token` 只给**设备（Noise）配对会话**铸
Bearer，浏览器 cookie 会话被 core 明确拒绝（`PERMISSION_DENIED` + `reason=cookie_session`，
`blob/rpc.py` §5.3 拍板 Q1）。本客户端目前**只有 cookie 配对**（`POST /ui/session` 换
`__Host-ac_ui`，全仓没有 Noise 实现），所以即使接上文件选择器，真机上传也会在「取凭据」
这一步被拒绝。本棒做的是把这条拒绝变成一句能读的话（`BLOB_COOKIE_SESSION_MESSAGE`），
而不是让用户看到 core 的英文原话。**要让附件真正可用，前面还差一棒「Noise 设备配对」。**

## 二、六条路由的实际形状（逐条从 `core/vade/blob/http.py` 的 `_dispatch` 读出）

> 路由前缀不是猜的：`ROUTES` 表（http.py:44-51）与 `blob/rpc.py` 的 `BLOB_TOKEN_ENDPOINTS`
> 两处内容一致，且 `transport/server.py:609` 证实 `/ui/blob*` 与 `/ws` 挂在**同一个**
> data-plane ASGI app 上 —— 主机/端口与 `/ws` 完全相同，scheme 只由 `tls` 决定。

| # | 动作 | method + path | 请求 Content-Type / body | 成功回包 |
|---|---|---|---|---|
| 1 | 创建 / 续传 / 去重 | **`POST /ui/blob`**（注意：不是 `/ui/blob/upload`） | `application/json`：`{kind:"image"\|"file", sha256, size, mime, name[, width, height]}` | 201（新建）/ 200（去重或续传）：`{file_id, upload_id, dedupe, size, mime, pinned, expires_at, part_size, received, offset_next, confirmed_bytes, max_bytes}`。**去重命中时 `upload_id=null` 且 `file_id` 直接可用** |
| 2 | 分片 | `PUT /ui/blob/upload/{upload_id}?offset=N` | `application/octet-stream`，body = 该分片原始字节（上限 `part_size + 1 KiB`）；可选头 `x-vade-chunk-sha256` | 200 `{received:[[a,b)...], offset_next, confirmed_bytes, expires_at}`；同摘要重发同一片是**幂等 200**，不同摘要重叠 → 400 `chunk_conflict` |
| 3 | 探进度 / 续传 | `HEAD /ui/blob/upload/{upload_id}` | 无 body | 200 `{upload_id, size, part_size, received, offset_next, confirmed_bytes, expires_at, state}`。**body 由 `_json()` 写出，但 HTTP 服务端通常对 HEAD 抑制 body** |
| 4 | 完成 | `POST /ui/blob/upload/{upload_id}/complete` | `application/json`：`{sha256, size}` | 201 `{file_id, sha256, size, mime, name, width, height, pinned, expires_at, thumb, status}` |
| 5 | 中止 | `DELETE /ui/blob/upload/{upload_id}` | 无 body | **204，幂等**（未知/畸形 id 也 204；只删上传会话，已完成的 blob 不受影响） |
| 6 | 取文件 | `GET\|HEAD /ui/blob/{file_id}[?v=thumb]` | 无 | 200 字节流（ETag=`"sha256:…"`、支持单段 Range）+ HEAD 回 `X-Vade-File-Id/Sha256/Size/Scan/Pinned/Expires-At` |

几条硬约束（都来自源码，不是推测）：

- `multipart/form-data`、`text/plain`、表单编码一律 **415**（`_require_content_type`，§8.2：
  它们是 CORS simple request，会跳过保护 cookie 凭据的 preflight）；
- 分片 `offset` 必须落在 `part_size` 边界上、长度 ≤ `part_size`、不得越过声明 size
  （`service._put_part_locked`）；
- `part_size` 由**服务端**钳制在 `[min(5 MiB, cap), cap]`（默认 cap 10 MiB，`settings.py`），
  客户端必须用回包里的 `part_size`，不能自己定；
- `complete` 会重新量尺寸、重算 sha256、解析容器头，客户端声明的任何数字都不算数。

## 三、实现映射

### `composeApp/src/commonMain/kotlin/vade/ui/pages/real/RealAttachmentUploader.kt`（新）

| 元素 | 作用 |
|---|---|
| `fun interface BlobCredentials` | 一次 `ui/blob.token` 的令牌来源（suspend，按需铸） |
| `class KtorBlobChannel(...) : BlobHttpChannel` | 真有线执行器：拼 `baseUrl + path`、带 Bearer、按请求给 Content-Type、`withTimeout`、读原始 body。**复用数据层已有的 `BlobHttpRequest/Response`**，没有第二套请求类型 |
| `class RealAttachmentUploader(byteSource, channel) : AttachmentUploader` | 协议状态机：begin → HEAD 精修 → PUT 缺口 → complete；失败/取消 → DELETE |
| `object NoPickerByteSource` | 本棒无选择器时的字节来源：出网前明确失败 |
| `RealAttachmentUploader.baseUrlOf(config)` | `scheme` 只由 `config.tls` 决定，host/port 原样 |

流程细节：

1. **预检**（name/mime/size/宽高成对）→ 读字节 → 校验 `bytes.size == sizeBytes` → commonMain
   纯 Kotlin `Sha256`（复用 `vade.ui.data.Sha256`，没有第二份 SHA-256）→ `POST /ui/blob`；
2. 回包 `dedupe=true && file_id != null` → 零字节出网，`onProgress(1f)`，直接返回 file_id；
3. 否则取 `upload_id` / `part_size` / `offset_next`，再发 `HEAD /ui/blob/upload/{id}`：
   - 200 且有 body → 用 `received` 的**全部已收区间**算缺口（不只是连续前缀，乱序落地的
     分片也算已收），进度起点 = 已收字节数；
   - body 缺失（服务端抑制 HEAD body，这是常态）/ 5xx / 形状不认识 → 退回 begin 的
     `offset_next`，上传照常完成；
   - 401/403/404/410 → 直接失败（会话没了或凭据不对，继续发分片只会白撞一次）；
4. 逐缺口发 `PUT`，偏移从缺口起点按 `part_size` 走（天然对齐），每片 200 后累加已确认字节
   并回调进度；`confirmed == size` 时不回调 0.999，留给最后的 `1f`；
5. `POST …/complete {sha256, size}` → `file_id` → `onProgress(1f)` → 返回；
6. 任何异常/取消：`withContext(NonCancellable) { DELETE /ui/blob/upload/{id} }`（best-effort，
   幂等 204）→ 取消原样重抛，其余包成 `UploadFailedException`（C-04 码留在消息里，
   该异常只有一个 message 形参）。

### 鉴权怎么带

- 凭据**唯一来源**是 `ui/blob.token`（RFC-0016 §4）：从已认证的 ws 会话为**调用连接的
  device_id** 铸 Bearer，默认 TTL 600 s，服务端只存 `sha256(token)`。
- 本棒把这条闸门从 `RealAdapters(...)` 的构造参数提升为 `RealSessionSource` 的字段
  （`_blobGate`）：`connect()` 建、`disconnect()` 清，**适配器包与新上传器共用同一个
  `BlobUploadGate`**，于是「30 s 新鲜窗口 / 单飞 / 不支持粘住」只有一份实现。
- 新增 `RealSessionSource.blobToken(): String`：走同一个 gate，`Unsupported` → `UNSUPPORTED`
  + 「该 core 不支持附件上传」原文；`PERMISSION_DENIED` + `reason=cookie_session` → 换成
  中文可读提示（见 §一 第二条边界）；其余真故障原样穿透。
- 每个 HTTP 交换现取一次 token（`credentials.token()`），长上传跨过新鲜边缘会重铸而不是
  拿过期凭据跑完全程；token 只活在 `exchange` 的栈帧里，不进字段/日志/异常文案。
- cookie 模式（`__Host-ac_ui` + Origin + Sec-Fetch-Site + CSRF 四道闸）不适用于原生端，
  本类不走；core 的 `ui/blob.token` 本身也会拒掉 cookie 会话。
- **TLS 档位跟着 `/ws` 走**：`platformHttpClient(config.allowInsecureTls)` —— 否则用户确认
  过自签证书的 core 会出现「WS 能连、上传永远失败」。

### 接线

- `VadeApp.rememberSessionChat` 真源分支：`ChatState(id, turns = RealChatTurnGateway(...),
  uploader = realSources.uploader)`。**`ChatState` 构造签名与 `AttachmentUploader` 接口一字未改**
  （只是把一个已有参数传进去）。假源分支不变。
- `RealSources` 新增 `val uploader: AttachmentUploader`（lazy 一份 `KtorBlobChannel` +
  `platformHttpClient`，`close()` 时关掉），并新增构造参数 `blobBytes: BlobByteSource =
  NoPickerByteSource`，将来接选择器只需在构造真源处传实现。
- `RealSessionSource` 顺手得到 `blobToken()`；`RealAdapters` 拿到的是同一个 gate（行为不变）。

## 四、单测覆盖

`composeApp/src/desktopTest/kotlin/vade/ui/pages/real/RealAttachmentUploaderTest.kt`（18 条）。

用 **`MockEngine`** 而不是又一个 `BlobHttpChannel` 假实现：本棒新增的正是「HTTP + 凭据 +
base URL」，只有在真 Ktor 栈上才看得见 method / path / query / `Authorization` /
`Content-Type` / 请求体字节。`FakeCore` 不是按脚本回包，而是**记账**：它按 `chunks.py` 语义
维护已收区间、断言 offset 落在 `part_size` 边界、长度不超分片，并从同一份账算出 begin 的
`offset_next` 与 HEAD 的 `received`。

| 用例 | 钉住什么 |
|---|---|
| `chunkedUploadWalksPartsOnPartBoundariesAndReturnsTheFileId` | 分片顺序 `0,4,8` / 长度 `4,4,2`；begin 是 `POST /ui/blob`；complete 在最后；进度 `0.4, 0.8, 1` |
| `beginCarriesTheDeclaredDigestAndTheImageDimensions` | begin body 的 `kind/width/height/sha256`（摘要与纯 Kotlin 实现对齐） |
| `dedupeHitMovesNoBytesAndReportsFullProgress` | 去重命中只有一次 POST，零分片，进度直接 1f |
| `headResumeSendsOnlyTheGapsAndStartsProgressFromTheServersBytes` | **续传核心**：已收 `[0,4)+[8,10)` → 只发 `[4,8)`；进度从 0.6 起（不重报） |
| `headWithSuppressedBodyFallsBackToBeginOffsetNext` | HEAD 无 body（真服务端常态）→ 退回 `offset_next`，只发 8 |
| `headServerErrorAlsoFallsBackToBeginInsteadOfFailingTheUpload` | HEAD 5xx 不判死上传 |
| `headNotFoundFailsLoudlyAndStillAbortsTheSession` | HEAD 404 → 不发任何分片，仍 DELETE 清理 |
| `aRejectedPartAbortsTheSessionAndSurfacesTheCoreCode` | 分片 400 → DELETE + `UploadFailedException`（含 C-04 码与原话），进度不出 1f |
| `cancellationAbortsTheSessionAndRethrowsInsteadOfFailing` | 取消 → 先取消再 DELETE（DELETE 是最后一次调用），异常原样重抛 |
| `completeFailureAbortsAndNeverHandsBackAFileId` | complete 失败同样中止，不返回 file_id |
| `everyExchangeCarriesTheDeviceBearerAndTheContractContentType` | 全链 `Bearer tok-abc`；begin/complete = `application/json`，分片 = `application/octet-stream` |
| `declaredSizeMismatchNeverTouchesTheNetwork` | 声明 10 / 实际 6 → 零请求 |
| `beginWithoutUploadIdOrDedupeIsAProtocolMismatch` | 畸形 begin → `PROTOCOL_MISMATCH` |
| `theBaseUrlOnlyFollowsTheTlsFlagAndKeepsTheWsPort` | `http://host:port` / `https://host:port`，端口不变 |
| `noPickerByteSourceFailsBeforeAnyNetworkCallAndSaysWhy` | 无选择器 → 出网前失败，零请求 |
| `aCompletedSessionWithEveryRangeReceivedOnlyCompletes` | 极端续传（HEAD 说全收到了）→ 零分片，只 complete |
| `headIsOnlyRequestedWithTheSessionIdItJustGot` | HEAD 路径正确、不带 offset |
| `realSourcesHandsTheChatARealUploaderWhoseByteSourceIsTheUnwiredPicker` | 组合根回归：`RealSources.uploader` 是 `RealAttachmentUploader`（不是 InMemory），且默认字节来源给出「选文件需后续棒次」 |

## 五、验证

```
gradle :composeApp:compileKotlinDesktop        → BUILD SUCCESSFUL
gradle :composeApp:compileKotlinWasmJs         → BUILD SUCCESSFUL
gradle :composeApp:compileTestKotlinDesktop    → BUILD SUCCESSFUL
xvfb-run -a gradle :composeApp:desktopTest --rerun-tasks --no-daemon
                                               → BUILD SUCCESSFUL
```

`desktopTest` 汇总（`composeApp/build/test-results/desktopTest/*.xml`，123 个 class）：

```
tests 1375 · failures 0 · errors 0 · skipped 1
```

基线 1357 / 0 failed，本棒新增 18 条，合计 1375 / 0 failed。跳过的那 1 条是基线既有的
（与 blob 无关）。

## 六、没验证 / 遗留

1. **拿不到设备凭据（阻塞，见 §一）**：core 的 `ui/blob.token` 拒绝 cookie 会话，而本
   客户端只有 cookie 配对。要让附件真能用，前置是「Noise 设备配对」这一棒；本棒把该拒绝
   映射成 `BLOB_COOKIE_SESSION_MESSAGE` 的中文提示。
2. **文件选择器（三端各一套）仍未接** —— 本棒明确不做。真源下点回形针仍会用夹具的
   `PendingAttachment`（假名字/假大小），得到一条「还没有文件选择器」的可重试失败 chip。
3. **没有对真 core 做端到端上传**。所有断言都在 `MockEngine` 上（形状、字节、凭据、状态
   机）。本仓有一套真 core e2e 夹具（`RealCoreE2ETest` / `CoreHandle`，真 uvicorn + 真
   SQLite），但它走的是 **cookie 配对**，`ui/blob.token` 会按上一条拒绝 —— 拿不到 Bearer
   就发不出第一个 `POST /ui/blob`。要跑通真机链路，需要先有设备配对（或临时在测试里造一个
   `blob_tokens` 行，那是伪造凭据，没做）。
4. **HEAD 的 body 在真服务端可能被抑制** —— 代码把它当常态（退回 `offset_next`），但
   「真 core 的 HEAD 到底带不带 body」没有实测；这决定续传能省多少流量，不影响正确性。
5. **未发 `x-vade-chunk-sha256`**：core 支持分片级摘要校验，本棒没带（整文件 sha256 已发）。
6. **并发分片未做**：core 允许每 upload 3 个并发 PUT，本棒顺序发（顺序发让进度单调最简单）。
7. **`RealAdapters.uploader()` 仍是未接线形态**（`UnwiredBlobChannel`）—— 那是另一个消费口
   （`AdapterProvider`），本棒只把 `RealSources.uploader` 接进 `ChatState`。两条上传路径
   并存是历史结构，建议下一棒合并。
8. **`GET /ui/blob/{file_id}` 未被本类使用**：上传后渲染（图片/缩略图）走读路径，本棒只负责
   「把字节传上去拿到 file_id」。
9. **依赖未动**：`build.gradle.kts` 一字未改（Ktor 已在依赖里，`ktor-client-mock` 已在
   desktopTest）。
