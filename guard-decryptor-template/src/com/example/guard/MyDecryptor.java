package com.example.guard;

import com.ayu.video.GuardDecryptor;
import java.io.File;

/**
 * Guard 解密包的空壳模板：只规定形状，不含任何解密能力。
 *
 * App 对解密器的全部要求：
 * - 公开无参构造（App 用 getDeclaredConstructor().newInstance() 创建）
 * - 实现 com.ayu.video.GuardDecryptor（接口在 compile-only/ 里，只用来编译，打包时不放进 jar）
 * - decrypt(encrypted, workDir)：入参是 App 下载的 spider.jar.enc（前 4 字节 "CSJ1"，之后全是密文），
 *   返回 workDir 内新建的明文 jar（ZIP 魔数 PK\x03\x04，含 classes.dex）；抛异常即解密失败，App 会明说。
 * - 需要 native .so 时放包的 lib/<abi>/ 下，App 在调 decrypt() 之前会先 System.load。
 */
public class MyDecryptor implements GuardDecryptor {

    public MyDecryptor() {
    }

    @Override
    public File decrypt(File encrypted, File workDir) {
        // ===== 唯一需要填真实逻辑的地方 =====
        // 真正解密需要 Guard 的算法与密钥，那东西只在加密方手里，没有公开的算法与密钥，
        // 本模板没有、也填不进去。谁手里有解密能力，谁把下面这行换成真实解密即可：
        // 读 encrypted 的字节 -> 解密 -> 把明文 jar 写进 new File(workDir, "spider.jar") -> 返回它。
        throw new IllegalStateException("解密逻辑未实现：需要 Guard 解密算法与密钥");
    }
}
