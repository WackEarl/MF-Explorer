/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import me.zhanghai.android.files.provider.root.RootStrategy

/**
 * Loads [ProviderHooks] a second time, from its original class file, so that its hooks hold the
 * defaults the production code declares. The shared object cannot give them back once a test
 * has installed the hooks of the app, and a copy of the defaults written out in a test would hide
 * a changed default. The other classes (the file system, [Path], [TrashPathDefaults]) come from
 * the loader of the test, so the defaults run the real code.
 */
private object PristineProviderHooks {
    private const val NAME = "me.zhanghai.android.files.provider.common.ProviderHooks"

    private class Loader(parent: ClassLoader) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name != NAME && !name.startsWith("$NAME$")) {
                return super.loadClass(name, resolve)
            }
            return synchronized(this) {
                findLoadedClass(name) ?: define(name)
            }
        }

        private fun define(name: String): Class<*> {
            val bytes = parent.getResourceAsStream(name.replace('.', '/') + ".class")
                ?.use { it.readBytes() }
                ?: throw ClassNotFoundException(name)
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    private val hooks: Class<*> = Loader(ProviderHooks::class.java.classLoader!!).loadClass(NAME)

    @Suppress("UNCHECKED_CAST")
    fun <T> default(property: String): T {
        val instance = hooks.getField("INSTANCE").get(null)
        return hooks.getDeclaredField(property).apply { isAccessible = true }.get(instance) as T
    }
}

/** The default of [ProviderHooks.isInTrash] as the production code declares it. */
fun defaultIsInTrashHook(): (Path) -> Boolean = PristineProviderHooks.default("isInTrash")

/**
 * Puts every hook of [ProviderHooks] back to its declared default. Tests that install the hooks
 * of the app call this afterwards, so the state does not leak into other test classes that run in
 * the same JVM.
 */
fun resetProviderHooks() {
    ProviderHooks.rootStrategy = PristineProviderHooks.default<() -> RootStrategy>("rootStrategy")
    ProviderHooks.archiveFileNameEncoding =
        PristineProviderHooks.default<() -> String>("archiveFileNameEncoding")
    ProviderHooks.storageVolumes =
        PristineProviderHooks.default<() -> List<android.os.storage.StorageVolume>>("storageVolumes")
    ProviderHooks.isInTrash = defaultIsInTrashHook()
}
