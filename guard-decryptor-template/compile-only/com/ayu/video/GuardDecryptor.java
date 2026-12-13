// 仅供编译用：与 App 内 com.ayu.video.GuardDecryptor 的方法签名一致。
// 打包时绝不能放进 decryptor.jar，否则运行时接口类会重复、App 强转失败。
package com.ayu.video;

import java.io.File;

public interface GuardDecryptor {
    File decrypt(File encrypted, File workDir);
}
