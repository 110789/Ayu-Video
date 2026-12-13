# Guard 解密包模板（空壳，只有形状，没有解密能力）

## 包长什么样
- `decryptor.json`：`{"class": "com.example.guard.MyDecryptor"}`，实现接口的类全名。
- `decryptor.jar`：dex jar，ZIP 里只有 `classes.dex`，含上面那个类；**不要**把 `GuardDecryptor` 接口本身打进去，否则 App 强转失败。
- `lib/<abi>/`（可选）：解密器要用的 native `.so`，如 `lib/arm64-v8a/libxxx.so`，App 调 `decrypt()` 前会先 `System.load`。

## 放哪里
手机上 App 私有目录 `/data/data/com.ayu.video/files/guard/`（root 文件管理器或 adb push 过去），放进 `decryptor.json` + `decryptor.jar`（+ 可选的 `lib/`）。App 下次遇到 CSJ1 加密壳就会先看这里。

也可以从 App 里导入：`./build.sh` 编出 `decryptor.jar` 后，把 `decryptor.json` + `decryptor.jar`（+ 可选 `lib/`）打成一个 zip，在 App「我的 → 扩展 → Guard 解密包」里选这个 zip 导入；也可以分别选 `decryptor.json` 与 `decryptor.jar` 两个文件。

## 怎么编
`./build.sh`（需 JDK + Android build-tools 的 d8，路径在脚本里改）。编完检查 `unzip -l decryptor.jar` 只有 `classes.dex`。

## 契约
- 类须有公开无参构造，实现 `com.ayu.video.GuardDecryptor`。
- `decrypt(encrypted, workDir)` 返回 `workDir` 内新建的明文 jar（ZIP 魔数，含 `classes.dex`）；抛异常即解密失败，App 会明说，不假装能解。

## 关键实话
模板的 `decrypt()` 现在就是抛异常的空壳，装上去 App 会报解密失败，这是预期的。**真正解密需要 Guard 的算法与密钥，那东西只在加密方手里，没有公开的**——没有它，这个包解不出任何东西。谁手里有解密能力，谁把 `MyDecryptor.decrypt()` 的身体填上就能用。不要指望从别的 App 里把密钥抠出来，那是逆向别人的商业加密产品，这条线我们不碰。
