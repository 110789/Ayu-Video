package com.fongmi.quickjs;

import java.io.Closeable;

/**
 * v1.0.58：最小兼容桩，不是真的 WASM 运行时。
 *
 * <p>来历：FongMi 的 custom_spider.jar 里 Demo 蜘蛛的 action("wasm") 分支要用到
 * {@code com.fongmi.quickjs.WasmRuntime}（dexdump 反汇编钉死：Demo.action 里调了
 * {@code new WasmRuntime()}、{@code compile(byte[])}、{@code instantiate(Module)}、
 * {@code Instance.call(String, Object[])} 与三处的 {@code close()}；其余方法
 * homeContent/categoryContent/detailContent/searchContent/playerContent 都不碰它）。
 * 但这个类既不在 jar 里，也不在本 App 里——真机上 Demo 一加载就报
 * NoClassDefFoundError（"Failed resolution of: Lcom/fongmi/quickjs/WasmRuntime;"，
 * 旧的报错解析还把它截成假类名 "Failed"）。本 App 没有 QuickJS 的 WASM 运行时，
 * 也不打算造一个：这里只按上游同名同签名补齐 Demo 实际调用的方法，让蜘蛛能加载、
 * 能过验证、能走完 home/category/detail/search/player；wasm 演示项本身调到
 * compile/instantiate/call 时诚实抛 UnsupportedOperationException，不伪造成功、
 * 不编造上游实现。App 内其它地方不调这个类。</p>
 *
 * <p>R8 注意：这个类只被外部 jar 经 DexClassLoader 按名链接，编译期看不见调用点，
 * 已在 app/proguard-rules.pro 里 keep 住整个 com.fongmi.quickjs 包，删了会在真机上炸。</p>
 */
public class WasmRuntime implements Closeable {

    public WasmRuntime() {
    }

    /** WASM 演示不可用：本 App 不提供 WASM 运行时。 */
    public Module compile(byte[] wasm) {
        throw new UnsupportedOperationException("本 App 不支持 WASM 演示（缺少 WASM 运行时）");
    }

    /** WASM 演示不可用：本 App 不提供 WASM 运行时。 */
    public Instance instantiate(Module module) {
        throw new UnsupportedOperationException("本 App 不支持 WASM 演示（缺少 WASM 运行时）");
    }

    @Override
    public void close() {
        // 桩没有持有任何资源。
    }

    public static final class Module implements Closeable {
        @Override
        public void close() {
            // 桩没有持有任何资源。
        }
    }

    public static final class Instance implements Closeable {
        /** WASM 演示不可用：本 App 不提供 WASM 运行时。 */
        public Object[] call(String name, Object[] args) {
            throw new UnsupportedOperationException("本 App 不支持 WASM 演示（缺少 WASM 运行时）");
        }

        @Override
        public void close() {
            // 桩没有持有任何资源。
        }
    }
}
