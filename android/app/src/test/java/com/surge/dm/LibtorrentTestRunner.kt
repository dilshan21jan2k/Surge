package com.surge.dm

import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.internal.bytecode.InstrumentationConfiguration

/**
 * Loads libtorrent4j's classes once, outside Robolectric's per-test sandboxes. A JNI library can belong to
 * only one class loader, so this keeps the native library usable from every test class in the run.
 */
class LibtorrentTestRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .doNotAcquirePackage("org.libtorrent4j")
            .build()
}
