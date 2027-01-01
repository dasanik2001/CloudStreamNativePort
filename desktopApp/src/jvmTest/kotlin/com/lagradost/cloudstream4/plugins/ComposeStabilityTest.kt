package com.lagradost.cloudstream4.plugins

import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Extensions compiled with Compose read `Plugin.$stable`, which the app's library doesn't have. */
class ComposeStabilityTest {
    /** A class whose static init reads `$stable` from [owner], like Compose-compiled extension code. */
    private fun readerOf(name: String, owner: String): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        cw.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "\$stable", "I", null, null).visitEnd()
        cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null).apply {
            visitCode()
            visitFieldInsn(Opcodes.GETSTATIC, owner, "\$stable", "I")
            visitFieldInsn(Opcodes.PUTSTATIC, name, "\$stable", "I")
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0); visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    private class Loader(private val classes: Map<String, ByteArray>) : ClassLoader(ComposeStabilityTest::class.java.classLoader) {
        override fun findClass(name: String): Class<*> =
            classes[name.replace('.', '/')]?.let { defineClass(name, it, 0, it.size) } ?: throw ClassNotFoundException(name)
    }

    @Test
    fun libraryStableReadsBecomeZeroAndOwnReadsStay() {
        val plugin = "com/lagradost/cloudstream3/plugins/Plugin"
        val ext = readerOf("ext/MyPlugin", plugin)
        val own = readerOf("ext/Other", "ext/MyPlugin")

        // Unpatched, loading fails the way users saw it.
        val broken = runCatching { Class.forName("ext.MyPlugin", true, Loader(mapOf("ext/MyPlugin" to ext))) }
        assertTrue(broken.exceptionOrNull() is NoSuchFieldError, "${broken.exceptionOrNull()}")

        val ownNames = setOf("ext/MyPlugin", "ext/Other")
        val (fixed, n) = ComposeStability.rewrite(ext, ownNames)
        assertEquals(1, n)
        val (ownFixed, m) = ComposeStability.rewrite(own, ownNames)
        assertEquals(0, m) // the extension's own classes do have the field
        val loader = Loader(mapOf("ext/MyPlugin" to fixed, "ext/Other" to ownFixed))
        assertEquals(0, Class.forName("ext.MyPlugin", true, loader).getField("\$stable").getInt(null))
        Class.forName("ext.Other", true, loader)
    }

    /** The real extension from the report, when it's installed on this machine. */
    @Test
    fun film4kLoads() {
        val cs3 = File(System.getProperty("user.home"), ".cloudstream-desktop/plugins/430f620808b65f02/Film4K.cs3")
        if (!cs3.isFile) return
        val cache = Files.createTempDirectory("cs-stable-test")
        val r = DesktopPluginLoader(cache).load(cs3)
        assertTrue(r is DesktopPluginLoader.LoadResult.Success, (r as? DesktopPluginLoader.LoadResult.Failure)?.reason)
        println("Film4K loaded: ${r.plugin.manifest.name}")
    }

    /**
     * Extensions from the reports that use the Android app's CloudflareKiller / CommonActivity / Application,
     * when installed here: they load, and their home page runs without a missing-class error
     * (network errors from the sites themselves are fine).
     */
    @Test
    fun androidAppClassesAreThere() {
        val root = File(System.getProperty("user.home"), ".cloudstream-desktop/plugins")
        val files = root.walk().filter { it.name in setOf("Bollyflix.cs3", "Moviesmod.cs3", "Cinemacity.cs3", "IndStream.cs3") }.distinctBy { it.name }.toList()
        if (files.isEmpty()) return
        val cache = Files.createTempDirectory("cs-android-classes-test")
        for (f in files) {
            val r = DesktopPluginLoader(cache).load(f)
            assertTrue(r is DesktopPluginLoader.LoadResult.Success, "${f.name}: ${(r as? DesktopPluginLoader.LoadResult.Failure)?.reason}")
        }
        val apis = synchronized(com.lagradost.cloudstream3.APIHolder.allProviders) { com.lagradost.cloudstream3.APIHolder.allProviders.toList() }
        val names = listOf("BollyFlix", "Moviesmod", "CinemaCity")
        for (api in apis.filter { a -> names.any { it.equals(a.name, true) } }) {
            val result = runCatching {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeout(60_000) {
                        val page = api.mainPage.firstOrNull() ?: return@withTimeout null
                        api.getMainPage(1, com.lagradost.cloudstream3.MainPageRequest(page.name, page.data, false))
                    }
                }
            }
            val err = result.exceptionOrNull()
            println("${api.name}: ${err?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "home page OK (${result.getOrNull()?.items?.sumOf { it.list.size }} items)"}")
            assertTrue(err !is NoClassDefFoundError && err?.cause !is NoClassDefFoundError && err !is NoSuchMethodError, "${api.name}: $err")
        }
    }
}
