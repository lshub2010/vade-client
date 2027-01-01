# 客户端 0.10.0 发版步骤

1. 从 `release/v0.10.0` 的准确提交构建。检查 `contracts/vade` 的提交与主仓本次候选一致，保留 Android、桌面和 Web CI 记录。只有最终工作流已在默认分支注册后才能从 Actions 手动运行。
2. 在 GitHub 的 `client-release` 环境设置授权的发布密钥。使用 Secrets 保存 `VADE_ANDROID_KEYSTORE_BASE64`、`VADE_ANDROID_KEY_ALIAS`、`VADE_ANDROID_STORE_PASSWORD` 和 `VADE_ANDROID_KEY_PASSWORD`。在 Variables 中设置 `VADE_ANDROID_CERT_SHA256`，值为独立确认的证书 SHA-256 的 64 位十六进制串。限制环境到经审批的发布分支和标签，不要提交密钥或把密钥贴到日志中。
3. 在该发布分支手动运行 Release build 的 `candidate`。核对锁定的 Core、Android 包名、构建号 11、版本、证书及所有原生 ABI，检查 Windows MSI 和便携包、Web ZIP。保留四个文件、清单、清单 SHA-256 及运行号。自行在目标设备验证安装和升级。候选失败后发起新运行。
4. 获准后同步主仓、客户端及七个模块的 main，保留提交历史，核对九个仓库的同名标签指向候选提交。主仓稳定版标签只用于绑定源码，单独推送标签不会自动发布。
5. 在客户端 `v0.10.0` 标签上手动运行 `publish`，输入 `candidate_run_id` 和 `manifest_sha256`。发布使用同一批已核对的文件。主仓随后使用相同客户端清单摘要和 Core 手动 CI 运行号完成发布。
