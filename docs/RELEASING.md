# Releasing FKUB

**English** · [中文](#中文)

The rolling `latest` build is a **debug** build signed with the public key in `app/fkub-debug.keystore`. Anyone can sign an APK with that key, so it is for testing only.

Public releases are signed with a **private release key** that only the maintainer holds. CI reads it from GitHub Actions secrets when you push a tag such as `v1.0.0`, builds `:app:assembleRelease` and publishes a versioned (non-prerelease) GitHub Release with `FKUB-v1.0.0.apk`.

## Verifying a release

Every official release APK is signed with the certificate whose SHA-256 fingerprint is

`32:29:43:D1:20:1C:B3:42:D4:33:BC:D1:85:1B:A8:06:62:19:7B:F9:F1:8D:5E:AC:13:AE:32:C8:07:E4:CC:FB`

Check a downloaded APK with `apksigner verify --print-certs FKUB-v1.0.0.apk`. A different fingerprint means the file was not built by the maintainer.

正式版 APK 的签名证书 SHA-256 指纹如上；用 `apksigner verify --print-certs` 核对，指纹不同就不是维护者发布的。

## One-time setup

1. **Create the release key on your own computer** (needs a JDK, or use Android Studio → Build → Generate Signed App Bundle / APK → Create new):

   ```bash
   keytool -genkeypair -v -keystore fkub-release.jks -alias fkub -keyalg RSA -keysize 4096 -validity 10000
   ```

   Pick strong passwords and write them down.

2. **Back it up.** Keep `fkub-release.jks` and both passwords somewhere safe (a password manager plus an offline copy). If you lose them, you can never publish an update that installs over existing installs. Never commit the file.

3. **Add four secrets to an environment named `FKUB_KEY`** (GitHub → the repo → Settings → Environments → New environment → `FKUB_KEY` → Add environment secret). Only the release job can read them:

   | Secret | Value |
   |---|---|
   | `FKUB_KEYSTORE_BASE64` | the keystore file as base64 (see below) |
   | `FKUB_KEYSTORE_PASSWORD` | keystore password |
   | `FKUB_KEY_ALIAS` | `fkub` (or the alias you chose) |
   | `FKUB_KEY_PASSWORD` | key password |

   Base64 of the file:
   - macOS: `base64 -i fkub-release.jks | pbcopy`
   - Linux: `base64 -w0 fkub-release.jks`
   - Windows PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes("fkub-release.jks")) | Set-Clipboard`

## Each release

```bash
git tag v1.0.0
git push origin v1.0.0
```

Or without git: GitHub → Actions → **Android CI** → **Run workflow** → type `v1.0.0` in the version box → Run. The tag is created for you.

Before releasing, write what changed in `docs/release-notes/<version>.md` (for example `docs/release-notes/v1.0.1.md`, English and Chinese) and push it; CI puts that text at the top of the release page. 发布前把更新内容写进 `docs/release-notes/<版本号>.md` 并推送，CI 会把它放在发布页开头。

CI builds, signs and publishes **FKUB v1.0.0**. If the secrets are missing the job fails with a clear error and nothing is published.

Phones that have the debug build must uninstall it once before installing a release build (different signing keys). After that, every release installs over the previous one.

---

## 中文

滚动更新的 `latest` 是**调试版**，用仓库里公开的 `app/fkub-debug.keystore` 签名。任何人都能用这个签名，所以它只用于测试。

正式版用只有维护者持有的**发布签名**。推送 `v1.0.0` 这样的标签时，CI 从 GitHub Actions secrets 读取签名，构建 `:app:assembleRelease`，并发布带版本号的正式 Release（`FKUB-v1.0.0.apk`）。

### 一次性设置

1. **在你自己的电脑上生成发布签名**（需要 JDK，也可以用 Android Studio → Build → Generate Signed App Bundle / APK → Create new）：命令见上面英文部分。密码要设强一点并记下来。
2. **备份。** 把 `fkub-release.jks` 和两个密码放在安全的地方（密码管理器加一份离线备份）。丢了就再也无法发布能覆盖安装的更新。绝对不要提交到仓库。
3. **在名为 `FKUB_KEY` 的 Environment 里添加四个 secret**（GitHub → 仓库 → Settings → Environments → New environment → `FKUB_KEY` → Add environment secret；只有发布任务能读到）：`FKUB_KEYSTORE_BASE64`（签名文件的 base64，命令见上）、`FKUB_KEYSTORE_PASSWORD`、`FKUB_KEY_ALIAS`（`fkub`）、`FKUB_KEY_PASSWORD`。

### 每次发布

推送标签 `v1.0.0`（命令见上），CI 会自动构建、签名并发布。secret 缺失时会报错，不会发布任何东西。

装过调试版的手机，第一次装正式版前要先卸载一次（签名不同）。之后每个正式版都能直接覆盖安装。
