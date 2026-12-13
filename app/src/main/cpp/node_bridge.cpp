// v1.0.103 猫爪 Node JNI 桥：调 libnode.so 的 node::Start() 跑 bundle。
// 做法参考 nodejs-mobile 官方集成方式（Bionic libnode + JNI 驱动），
// 本文件为自写极小桥，不复制上游代码。
#include <jni.h>
#include <unistd.h>
#include <fcntl.h>
#include <cstdlib>
#include <cstring>
#include <string>

namespace node {
int Start(int argc, char** argv);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ayu_video_NodeBridge_startNode(JNIEnv* env, jobject /*thiz*/, jstring bundleDir) {
    const char* dirChars = env->GetStringUTFChars(bundleDir, nullptr);
    if (dirChars == nullptr) return -1;
    std::string dir(dirChars);
    env->ReleaseStringUTFChars(bundleDir, dirChars);

    // 工作目录与 NODE_PATH 都指向 bundle 目录：bundle 的 db.json 类
    // 缓存落自己目录，不污染 App 其他数据。
    chdir(dir.c_str());
    setenv("NODE_PATH", dir.c_str(), 1);
    setenv("HOME", dir.c_str(), 1);
    // 猫爪 bundle 惯例自选 9988 起端口；显式给 PORT 供认这个变量的
    // bundle 用，不认的自选，主进程轮询探活定位。
    setenv("PORT", "9988", 0);
    // 新式 CatPaw bundle 只认 DEV_HTTP_PORT/HOST（不读 PORT），两代都给。
    setenv("DEV_HTTP_PORT", "9988", 0);
    setenv("DEV_HTTP_HOST", "127.0.0.1", 0);

    // stdout/stderr 落 bundle 目录 node.log，主进程启动失败时读尾行报错。
    std::string logPath = dir + "/node.log";
    int logFd = open(logPath.c_str(), O_WRONLY | O_CREAT | O_APPEND, 0600);
    if (logFd >= 0) {
        dup2(logFd, STDOUT_FILENO);
        dup2(logFd, STDERR_FILENO);
        if (logFd > STDERR_FILENO) close(logFd);
    }

    // 入口是宿主 runner（NodeRuntime 写进 bundle 目录）：双代 bundle
    // 探测都在 runner 里，argv[1] 由 runner 改回 index.js 满足旧式
    // 自启动条件。
    std::string script = dir + "/runner.js";
    char arg0[] = "node";
    char* argv[] = {arg0, const_cast<char*>(script.c_str()), nullptr};
    return node::Start(2, argv);
}
