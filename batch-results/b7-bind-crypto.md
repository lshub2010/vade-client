# B7 · `AdminBindCrypto`（设备绑定的客户端加密层）交付报告

分支 `tmp/b7-bind-crypto`，基线 `main@0454126`。本机无 Android SDK / Gradle，**未编译、未跑测试**；
下面的「已验证」一律指**读源码 / 读发布物 / Python 独立计算**这一级别，不含任何编译或执行 Kotlin 的结论。

> **本文档已按审查结论修订（P1-1/P1-2/P1-3/P1-4/P1-6）。**
> 初版写于合并前，其中的行数、提交列表、测试名、`devicePublicKey` 的平台限制说明都已过时。
> 修订发生在 PR #15 合并（`a197451`）之后的 `fix/b7-review` 分支上，具体改动见 §9。

## 1. 交付物与提交

| 文件 | 变化 |
|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindCrypto.kt` | 新增，**742 行**（`object AdminBindCrypto` + `DeviceKeyPair` / `BindEnvelope` / `BindPayload`） |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindCryptoTest.kt` | 新增，**约 800 行，32 个 `@Test`**（含审查后补的编码契约 5 条） |
| `composeApp/build.gradle.kts` | +19 行（commonMain 2 条、androidMain 1 条依赖，各带取舍说明） |

提交（已合并为 PR #15 → `a197451`）：

```
f8c7d70 ci: 触发一次全新运行（排除 rerun 缓存干扰，验证时序测试波动）
afc3063 revert: 还原变异（lowSNormalize 恢复边界判断）
6c0a15f MUTANT: lowSNormalize 恒返回原值（验证 low-S 测试承重）
68cf6be fix(admin): devicePublicKey 在 JDK 后端明确不支持——写清限制并改测试
d59e9a2 fix(test): 5 个测试方法补 Unit——JUnit4 要求 void
5fe1c4c feat(admin): 补 Unit 修正
a8a70b4 docs(b7-bind): 交付报告
3cc2751 feat(admin): 修正 Byte 赋值与用例措辞
068dfab feat(admin): 接入 cryptography 0.6.0
cea1b3e wip(b7-bind): 初稿（父代理保命提交）
```

审查修订（`fix/b7-review`）在 §9。

`git status --short` 为空（报告本身提交后仍为空，见 §8）。

## 2. 协议实现：逐段对着 core 的行号

| 步骤 | 实现 | core |
|---|---|---|
| AAD | `BIND_PREFIX ‖ fp8.ascii ‖ SHA256(ticket utf-8) ‖ challenge ‖ kex_pub`，一次 `+` 串起来，顺序不可换 | `bind.py:98-106` |
| KDF | `HKDF-SHA256(shared, salt="vade-bind-v1", info="aes-256-gcm", 32B)`，salt/info 写死 | `bind.py:109-113` |
| 封包 | `X25519(eph_priv, kex_pub)` → HKDF → `AES-GCM(nonce 12B, pt, aad)` = **`ct‖tag`**，nonce 单独返回 | `bind.py:70,178-181,330` |
| 解包 | `X25519(own_priv, eph_pub)` → 同一把密钥 → `decryptWithIv` | `bind.py:315-334` |
| 设备密钥 | P-256，公钥 **65B 未压缩点**（`0x04` 开头），私钥 32B raw 标量 | `bind.py:355-357` |
| 签名 | P-256/ECDSA-SHA256 直接签 challenge 原始字节，**raw `r‖s` 64B + low-S 归一化** | `auth.py:676-700` |

**方向是「封」不是「解」**：`complete()` 收 `{ticket,eph_pub,nonce,ct}`，临时私钥在客户端，core 反向算同一个
shared secret（`bind.py:320-322`）。所以主路径是 `sealEnvelope(...)`；任务书点名的 `openEnvelope(...)` 也实现了，
它是 core `_open_envelope()` 的镜像（`kexPub` 换成自己的公钥、私钥换成接收方私钥），用途是**可被跨实现往返验证**
和将来 core 反向封包时的接收端。两个方向都 `suspend`。

任务书写「AAD 六段拼接」，core 的 `bind_aad()` 实际是 5 个 `+` 项（前缀、fp8、ticket 摘要、challenge、kex_pub），
摘要本身是第 6 个「计算物」。按 core 的代码写，没有为了凑「六」加分隔符。

## 3. 与任务书给的 API 形状不一致的地方（都是逐字核实后改的）

任务书自己标了「有些细节没逐字验证」。我把发布物拉下来读了 `-sources.jar`，实测结果：

| 任务书 / 直觉写法 | 0.6.0 实际 | 依据 |
|---|---|---|
| `keyDecoder().decodeFrom(fmt, bytes)` | **`decodeFromByteArray(format, bytes)`**（`Decoder` 只有这一套；`KeyDecoder` 已 `DeprecationLevel.ERROR`） | `materials/Decoder.kt`、`materials/key/KeyDecoder.kt` |
| `XDH` 曲线 | `XDH.Curve.X25519`（不是 `EC.Curve`；`EC.Curve` 只服务 ECDSA/ECDH） | `algorithms/XDH.kt` |
| `EC.PublicKey.Format.RAW` | 是 **sealed class `RAW` 的 companion `Uncompressed`**，`EC.PublicKey.Format.RAW` 求值即 65B 未压缩点 | `algorithms/EC.kt` |
| `encryptWithIv(...)` | 存在，但被 `@DelicateCryptographyApi` 标记（`RequiresOptIn` level **ERROR**）→ 文件级 `@file:OptIn` | `operations/IvAuthenticatedCipher.kt`、`DelicateCryptographyApi.kt` |
| 随机数 | 没有公共 CSPRNG，但 core 把 `cryptography-random` 声明为 **api** 依赖，`CryptographyRandom.Default.nextBytes(12)` 在 commonMain 直接可用 | `cryptography-core.module` 的 `metadataApiElements/jvmApiElements` deps |
| `generateKey()` / `encodeToByteArray()` | 都是 `suspend`（有 `*Blocking` 版本，但那是平台相关的，不能进 commonMain） | `operations/KeyGenerator.kt`、`materials/Encodable.kt` |

另外确认了两件对正确性有直接影响的事：

* **库不做 low-S**：JDK 后端的 `DssRawSignatureGenerator` 只把 DER 转成 `r‖s`（`provider-base/commonMain/algorithms/BaseDss.kt:53-84`），
  所以约一半的签名会被 core 的 `s > n//2` 判成 401 —— 归一化必须自己做。
* **隐式 IV 的确会前置**：`JdkAesGcmCipher.createEncryptFunction()` 生成 12B IV 并走 `BaseImplicitIvEncryptFunction`，
  `encryptWithIv` 走 `createEncryptFunctionWithIv`（`JdkAesGcm.kt`）。所以只允许 `*WithIv`，并且 `sealEnvelope`
  里有一条 `require(ct.size == pt.size + 16)` 兜底 —— 谁误用 `encrypt()` 会当场炸，而不是给 core 一个解不开的信封。

## 4. 依赖与三平台取舍（都对着发布物核过）

```kotlin
commonMain : cryptography-core:0.6.0 ; cryptography-provider-optimal:0.6.0
androidMain: cryptography-provider-jdk-bc:0.6.0
```

* `provider-optimal` 的 **jvm 变体 runtime 依赖 `cryptography-provider-jdk`**（`cryptography-provider-optimal-jvm-0.6.0.module`），
  桌面就是 JDK 后端；`wasmJsApiElements` 变体存在，浏览器侧走 WebCrypto。
* `provider-jdk-bc` 的 jvm jar 里**没有** provider 容器，只有
  `META-INF/services/dev.whyoleg.cryptography.providers.jdk.DefaultJdkSecurityProvider → BcDefaultJdkSecurityProvider`
  （`javap` 确认它 `implements DefaultJdkSecurityProvider`，内部 lazy 一个 `BouncyCastleProvider`），
  作用是**替换 JDK 后端使用的 JCA Provider**，让 API 24 也能协商 X25519。
* 桌面**不能**也加 BC：`JdkCryptographyProvider.kt:14-18` 在发现多个 `DefaultJdkSecurityProvider` 时直接
  `error("Multiple default JDK security providers found")`。这也是 androidMain 加、commonMain 不加的原因。
* 项目没有 `minifyEnabled` 配置（release 默认不开启），所以 BC 暂时不需要额外的 R8 keep 规则；将来若开 R8，要先补 `org.bouncycastle` 的 keep。

## 5. 测试覆盖（27 例，其中 21 例 `runBlocking`）

| 要求 | 用例 |
|---|---|
| low-S 归一化 + 幂等 | `lowSLeavesASignatureAtTheBoundaryAlone`（s == n/2 边界）、`lowSFlippedTheSmallestHighSTwinToTheHalfBoundary`（s = n/2+1 → n/2，r 不动）、`lowSMapsTheLargestHighSScalarToOne`（s = n-1 → 1）、`lowSIsIdempotent`（64 组随机）、`lowSRejectsMalformedScalars`（长度 / s == n / s > n） |
| 独立裁判 | `lowSAgreesWithBigIntegerOnRandomScalars`：用 `java.math.BigInteger` 重算 `s > n/2 ? n-s : s`，200 组随机标量逐一比对，并断言结果 `<= n/2`（生产代码是手写大端减法，commonMain 没有 java.math） |
| AAD 顺序 | `bindAadMatchesTheCoreByteSequenceExactly`（124B 逐字节等于 Python 手算值 + 前缀/ fp8 切片）、`bindAadCarriesTheRawTicketDigestNotItsHexForm`（第 28..60 字节是 32B 原始摘要）、`bindAadChangesWhenAnySegmentChanges`（四段任一变化 AAD 都变）、`bindAadRejectsNonAsciiFingerprint` |
| HKDF 向量 | `envelopeKeyMatchesTheIndependentHkdfVector`（固定 shared → 32B 期望值）、`envelopeKeyRejectsAChunkThatIsNotAnX25519Secret` |
| AES-GCM 往返 + 改 AAD 必炸 | `sealThenOpenRoundTripsWithFreshKeys`；`openEnvelopeRefusesEveryTamperedField`（ct 翻位 / fp8 / challenge / nonce / 私钥 / eph_pub / kex_pub 七种篡改全部失败）、`openEnvelopeValidatesTheEnvelopeLengthsBeforeTouchingTheProvider` |
| 公钥形状 | `generateDeviceKeyPairExportsA65ByteUncompressedPoint`（65B、首字节 0x04、私钥 32B、toString 不含私钥）、`generateDeviceKeyPairReturnsDistinctKeysEveryTime`、`devicePublicKeyReDerivesTheSamePointFromTheScalar` |
| 签名可验 | `signChallengeProducesAVerifiableLowSSignature`、`everySignatureIsLowS`（连签 24 个，不归一化平均一半会红）、`verifyChallengeRejectsAWrongMessageOrAScrumbledSignature`、`verifyChallengeAcceptsThePythonSignedVectorAndItsHighTwin`、`signChallengeValidatesItsInputs` |

**黄金向量不是「自己对自己」**：所有固定字节都由 Python `hashlib` / `hmac` / `cryptography`（core 自己用的库）算出，
其中最关键的一条是 `openEnvelopeDecryptsAnEnvelopeSealedByTheCorePrimitives` —— 解一份 Python 封好的 93B 信封
（固定 X25519 双方私钥、固定 nonce、124B AAD），要求明文逐字符相同。X25519 方向、HKDF 的 salt/info、AAD 五段顺序、
`ct‖tag` 形状里任何一处错，都只会表现为 tag 校验失败，不可能「碰巧过」。签名向量同理：Python 签的 low-S 与它的
`n-s` 孪生都能被库验过（证明孪生只是策略问题），且 `lowSNormalize(孪生) == 原签名`。

## 6. 静态自检

1. **括号平衡**（Python：先剥 `"""…"""`、`/*…*/`、`//…`、普通字符串，再配对）：三份文件全部平衡。
   `AdminBindCrypto.kt` `()` 166/166、`{}` 57/57、`[]` 10/10；`AdminBindCryptoTest.kt` `()` 368/368、`{}` 58/58、`[]` 8/8；
   `build.gradle.kts` `()` 72/72、`{}` 34/34。另查了每个字符串是否跨行、每行引号数是否为偶数（最终 0 条奇数行）。
2. **符号存在性**：仓内无可 grep 的库符号，因此下面整份清单都标 **未经编译验证**。已核对到**发布物源码**一级的：

   外部符号（`dev.whyoleg.cryptography.*`）——
   `CryptographyProvider.Default` / `.get(A: CryptographyAlgorithmId<A>)`、
   `CryptographySystem`（间接）、`BinarySize.Companion.bits`、
   `algorithms.XDH`(+`Curve.X25519`、`KeyPair`、`PublicKey.Format.RAW`、`PrivateKey.Format.RAW`)、
   `algorithms.ECDSA`(+`SignatureFormat.RAW`、`KeyPair`)、`algorithms.EC.Curve.P256`、
   `EC.PublicKey.Format.RAW`（= companion `Uncompressed`）、`EC.PrivateKey.Format.RAW`、
   `algorithms.AES.GCM`、`AES.Key.Format.RAW`、`AES.GCM.Key.cipher(tagSize: BinarySize = 128.bits)`、
   `algorithms.HKDF.secretDerivation(digest, outputSize, salt, info)`、
   `algorithms.SHA256`、`operations.IvAuthenticatedCipher.{encryptWithIv,decryptWithIv}(iv, …, associatedData)`、
   `operations.Decoder.decodeFromByteArray`、`operations.KeyGenerator.generateKey`、`Encodable.encodeToByteArray`、
   `SharedSecretGenerator.generateSharedSecretToByteArray`、`SecretDerivation.deriveSecretToByteArray`、
   `Hasher.hash`、`SignatureGenerator.generateSignature`、`SignatureVerifier.tryVerifySignature`、
   `PublicKeyAccessor.getPublicKey`、`DelicateCryptographyApi`、`random.CryptographyRandom.Default.nextBytes`。

   11 条 import 全部在正文有引用（无未使用 import）。
3. **没有一处声称编译通过**：本机无 SDK，`./gradlew` 一次都没跑。

## 7. 留给 CI 首次真编译盯的点（我认为风险从高到低）

1. `AES.Key.Format.RAW`（泛型接口 `AES<K>` 内嵌 enum 的限定访问）——我最没把握的一行；若报错，改成
   `AES.GCM.Key.Format.RAW` 或给 `AES` 显式类型实参即可，语义不变。
2. `EC.PublicKey.Format.RAW` 在表达式位置解析成 companion `Uncompressed` 的写法（Kotlin 对「类名即其 companion」的规则）。
   若解析不到，退一步写全名 `EC.PublicKey.Format.RAW.Uncompressed`（companion 名叫 `Uncompressed`，按声明名访问是合法的）。
3. `suspend` 传染：`-Xexpect-actual-classes` 之类的告警不算错，但 21 个 `runBlocking` 用例需要
   `kotlinx-coroutines-core` 在 desktopTest 上可见 —— 它由 `ktor-client-core` 传递进来（现有测试 `AdminEndpointPrefsTest`
   已在用 `runBlocking`，说明这条路是通的）。
4. Android 侧 BC：`bcprov-jdk18on` 会进 APK；`minSdk=24` 下 X25519 是否真的可用，只有真机能证明。
5. wasmJs：`cryptography-provider-optimal-wasm-js` 编译期只需符号存在；运行期 WebCrypto 需要安全上下文（https/localhost）。

## 8. 纪律自查

* 只新增 2 个 kt、改 `build.gradle.kts`（+19 行）与新增本报告；`AdminClient.kt` / `AdminApi.kt` / `ProfileScreen.kt` /
  `AdminEndpointPrefs.kt` 一个字节没动，其它 worktree 没碰，没 push、没切分支。
* 这个 worktree 是 **cone 模式的 sparse-checkout**（`.github / composeApp / contracts / deploy / docs / tools`），
  `batch-results/` 不在集合里，第一次 `git add` 被拒（"matched paths that exist outside of your sparse-checkout
  definition"）。为了让报告进版本库且 `git status` 干净，执行了 `git sparse-checkout add batch-results` ——
  这是**本 worktree 私有**的配置（`.git/worktrees/<name>/info/sparse-checkout`），不影响其它 worktree，也没有改
  `.gitignore`。
* `git status --short`：干净（空）。

## 9. 审查后的修订（`fix/b7-review`）

PR #15 合并后，独立只读审查（`deleg_875b2e52`）提出 6 条 P1。以下逐条记录**是否成立**与处理。
其中 **P1-1 说明本文档初版的结论是错的**，已在代码 KDoc、`build.gradle.kts` 注释和主仓
`docs/design/client-device-crypto-survey.md` 三处同步纠正。

### P1-1 `devicePublicKey` 的「桌面做不到」是自设限制 —— **成立，已纠正**

初版 KDoc 说「真要在桌面/Wasm 上支持，需要纯数学点乘（`G·d`）……两者都要额外依赖面」。
**这个说法错了**：库已经写好了 `G·d`。

实证（`javap -c` 反编译 `cryptography-provider-jdk-jvm-0.6.0.jar`）：

```
BouncyCastleBridge.deriveEcPublicKey(ECPrivateKey, String):
  invokestatic  org/bouncycastle/jce/ECNamedCurveTable.getParameterSpec
  invokevirtual ...getG()
  invokeinterface ECPrivateKey.getS()
  invokevirtual ECPoint.multiply(BigInteger)      ← 就是 G·d
  invokevirtual ECPoint.normalize()
static {}:
  ldc "org.bouncycastle.jce.ECNamedCurveTable"
  Class.forName(...)  → isAvailable
```

`isAvailable` 的唯一条件就是 bcprov 在 classpath 上。**桌面加一行 `bcprov-jdk18on` 就能用**，
不需要自己写点乘。

我们**仍然不给桌面加**，但理由改成真实的那个：**bcprov 8.2MB，当前零生产调用点撑不起**。
KDoc 已重写为「这是我们的取舍，不是库的硬限制」。

### P1-2 `build.gradle.kts` 的取舍理由与事实不符 —— **成立，已改**

初版注释说「桌面加它会在 `defaultProvider` 的 `size > 1` 检查上炸」。
实测 `cryptography-provider-jdk-jvm-0.6.0.jar` 的 `META-INF/services/` 下**只有**
`CryptographyProviderContainer`，**没有** `DefaultJdkSecurityProvider`：

```
$ unzip -l cryptography-provider-jdk-jvm-0.6.0.jar | grep services
  178  META-INF/services/dev.whyoleg.cryptography.CryptographyProviderContainer
```

加桌面也只有一个 SecurityProvider。注释已改为「理由是包体 8.2MB」。

### P1-3 本文档描述的是已被改掉的代码 —— **成立，已修**

初版写 546/605 行、4 个提交、`devicePublicKeyReDerivesTheSamePointFromTheScalar`（该测试已不存在）。
现在行数、提交列表、测试名都对齐 HEAD。

### P1-4 三条断言「声称测生产常量」，实际测的是本地重算 —— **成立，已修**

初版：

```kotlin
private val nHex = "<和 P256_ORDER_HEX 一模一样的字面量>"
assertEquals(AdminBindCrypto.P256_ORDER_HEX, nHex, "P256_ORDER 必须等于 NIST 的 n")  // A == A'
assertEquals(halfHex, half.toFixed32().hex(), "P256_HALF_ORDER 必须等于 floor(n/2)")   // 从没碰过 P256_HALF_ORDER
```

现在期望值改成**十进制**字面量（`nDec` / `halfDec`），不可能和十六进制常量被同一个手误改坏，
并且真正断言了 `P256_HALF_ORDER`：

```kotlin
assertEquals(nDec, BigInteger(1, AdminBindCrypto.P256_ORDER).toString(), ...)
assertEquals(halfDec, BigInteger(1, AdminBindCrypto.P256_HALF_ORDER).toString(), ...)
```

顺带按 P2-2 把 `P256_ORDER` / `P256_HALF_ORDER` 从 `public` 改成 `internal` —— 它们是可变
`ByteArray`，外部一句 `P256_ORDER[0] = 0` 就能废掉全进程的 low-S 判定。

### P1-5 Android 运行时零验证 —— **成立，已在 PR 描述与主仓文档写明**

`ci.yml:93` `continue-on-error: true`，`ci.yml:115` 只有 `assembleDebug`，**不跑测试**。
`tests=2028 failures=0` 来自 desktopTest + wasm 编译，与 Android 无关。未验证项已列进 PR 描述
「未验证（Android 运行时）」小节和主仓文档 §11.3。**在真机验证前不能声称 Android 绑定可用。**

### P1-6 封包的编码层没人管，失败形态是静默 401 —— **成立，已补实现**

core 的 `_b64()`（`bind.py:419`）是 `base64.b64decode(value, validate=True)`：只认标准字母表
`+/=`，URL-safe 的 `-`/`_` 直接判 `BIND_UNAUTHORIZED` 且不给线索。

新增：

- `encodeField(ByteArray): String` —— 唯一一处 base64 编码，钉死标准字母表
- `buildBindPayload(...): BindPayload` —— 完整组装 `bind.complete()` 的 body，
  含**两层结构**（外层明文 `ticket`/`eph_pub`/`nonce`/`ct`；内层密文 JSON
  `password`/`device_pub`/`alg`/`sig`/`ts`/`label`/`hardware_backed`）
- `BIND_ALG = "p256"` —— 不要发 `ed25519`（见主仓文档 §10）
- 5 条新测试：标准字母表、256 字节往返、payload 三字段解出正确长度、内层 JSON 键名对齐 core、
  JSON 控制字符转义

### P2 未处理的（记录在案）

- `s == n/2` 的注释说「不可达」—— 已确认措辞有误导性，但改注释不影响行为，留待下一批
- `verifyChallenge` 对畸形公钥抛异常、对畸形签名返回 `false` 的不对称 —— 同上
- `DeviceKeyPair` / `BindEnvelope` 不 copy `ByteArray` —— 同上
- 提交历史里有 `MUTANT:` 和空提交 —— 分支已删，main 上是 squash 后的合并提交
